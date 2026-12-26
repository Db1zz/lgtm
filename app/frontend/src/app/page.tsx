"use client";

import Editor, { loader, type Monaco, type OnMount } from "@monaco-editor/react";
import type { editor as MonacoEditor, IPosition } from "monaco-editor";
import Image from "next/image";
import Link from "next/link";
import { useEffect, useRef, useState, useSyncExternalStore, type KeyboardEvent as ReactKeyboardEvent } from "react";
import { AccountControls, useAccount } from "./account-context";

const EXAMPLE_CODE = `#include <iostream>
#include <vector>

int main() {
    std::vector<std::string> languages = {"C++", "WebAssembly", "WASI"};

    std::cout << "Hello from LGTM!" << std::endl;
    for (const auto& language : languages) {
        std::cout << language << std::endl;
    }
    std::cout << std::endl << "This message is an ominous portent." << std::endl;
    return 0;
}`;

const EASTER_EGG_PHRASE = "ominous portent";

function linkifyOutput(output: string) {
  return output.split(EASTER_EGG_PHRASE).flatMap((part, index) =>
    index === 0
      ? [part]
      : [
          <a
            key={index}
            href="https://ominousportent.com"
            target="_blank"
            rel="noopener noreferrer"
          >
            {EASTER_EGG_PHRASE}
          </a>,
          part,
        ]
  );
}

function decodeShareValue(value: string) {
  const bytes = atob(value);
  return decodeURIComponent(
    Array.from(bytes, (character) =>
      `%${character.charCodeAt(0).toString(16).padStart(2, "0")}`
    ).join("")
  );
}

type Panel = "code" | "output";

const PASTE_MODES = {
  override: { label: "Override", hint: "Replace everything" },
  cursor: { label: "Current line", hint: "Insert at the cursor" },
};
type PasteMode = keyof typeof PASTE_MODES;

function CircularArrow({ mirrored }: { mirrored?: boolean }) {
  return (
    <svg
      viewBox="0 0 24 24"
      width="16"
      height="16"
      fill="none"
      stroke="currentColor"
      strokeWidth="2"
      strokeLinecap="round"
      strokeLinejoin="round"
      transform={mirrored ? "scale(-1 1)" : undefined}
      aria-hidden="true"
    >
      <path d="M4 12a8 8 0 1 0 2.5-5.8" />
      <path d="M6.5 2.5v3.7h3.7" />
    </svg>
  );
}

async function writeClipboard(text: string) {
  if (navigator.clipboard) return navigator.clipboard.writeText(text);

  // Plain-HTTP origins such as http://lgtm.local have no Clipboard API.
  const focused = document.activeElement;
  const field = document.createElement("textarea");
  field.value = text;
  document.body.append(field);
  field.select();
  const copied = document.execCommand("copy");
  field.remove();
  // Selecting the field took focus away, e.g. from the editor when copying by shortcut.
  if (focused instanceof HTMLElement) focused.focus();
  if (!copied) throw new Error("Copy failed.");
}

export default function Home() {
  const { request } = useAccount();
  const [code, setCode] = useState(EXAMPLE_CODE);
  const [output, setOutput] = useState("");
  const [error, setError] = useState("");
  const [errorOutput, setErrorOutput] = useState("");
  const [errorStderr, setErrorStderr] = useState("");
  const [running, setRunning] = useState(false);
  const [loadingShared, setLoadingShared] = useState(false);
  const [uploadToIpfs, setUploadToIpfs] = useState(true);
  const [shareUrl, setShareUrl] = useState("");
  const [shareError, setShareError] = useState("");
  const [hasResult, setHasResult] = useState(false);
  const [editorReady, setEditorReady] = useState(false);
  const [editorError, setEditorError] = useState("");
  const [copied, setCopied] = useState<Panel | "share" | null>(null);
  const [clipboardNotice, setClipboardNotice] = useState<{ panel: Panel; message: string } | null>(null);
  const [pasteMenuOpen, setPasteMenuOpen] = useState(false);
  const pasteControlRef = useRef<HTMLDivElement | null>(null);
  const [pasteMode, setPasteMode] = useState<PasteMode>("cursor");
  const [canUndo, setCanUndo] = useState(false);
  const [canRedo, setCanRedo] = useState(false);
  // The server cannot know the platform, so it renders the Ctrl/Alt labels first.
  const isMac = useSyncExternalStore(
    () => () => {},
    () => navigator.userAgent.includes("Mac"),
    () => false
  );
  const shortcuts = isMac
    ? { undo: "⌘Z", redo: "⇧⌘Z", copy: "⌥C", paste: "⌥V" }
    : { undo: "Ctrl+Z", redo: "Ctrl+Y", copy: "Alt+C", paste: "Alt+V" };
  const [functions, setFunctions] = useState<{ name: string; line: number }[]>([]);
  const monacoRef = useRef<Monaco | null>(null);
  const editorRef = useRef<MonacoEditor.IStandaloneCodeEditor | null>(null);

  function extractFunctions(source: string) {
    const found: { name: string; line: number }[] = [];
    const pattern =
      /^\s*(?:template\s*<[^;{}]*>\s*)?(?:[\w:<>,~*&]+\s+)+([A-Za-z_]\w*(?:\s*::\s*[~A-Za-z_]\w*)?)\s*\([^;{}]*\)\s*(?:const\s*)?(?:noexcept(?:\([^)]*\))?\s*)?(?:->[^;{]+)?\{/gm;
    const controlFlow = new Set(["if", "for", "while", "switch", "catch"]);

    for (const match of source.matchAll(pattern)) {
      const name = match[1].replace(/\s+/g, "");
      if (controlFlow.has(name)) continue;
      const line = source.slice(0, match.index).split("\n").length;
      found.push({ name, line });
    }

    return found;
  }

  function setBasicDiagnostics(source: string) {
    if (!monacoRef.current || !editorRef.current) return;

    const model = editorRef.current.getModel();
    if (!model) return;

    const markers: MonacoEditor.IMarkerData[] = [];
    const delimiters: { char: string; line: number; column: number }[] = [];
    let inBlockComment = false;

    source.split("\n").forEach((rawLine, lineIndex) => {
      const lineNumber = lineIndex + 1;
      const line = rawLine.replace(/\/\/.*$/, "");
      let inString = false;
      let escaped = false;

      for (let columnIndex = 0; columnIndex < line.length; columnIndex += 1) {
        const char = line[columnIndex];
        const next = line[columnIndex + 1];

        if (inBlockComment) {
          if (char === "*" && next === "/") {
            inBlockComment = false;
            columnIndex += 1;
          }
          continue;
        }
        if (char === "/" && next === "*") {
          inBlockComment = true;
          columnIndex += 1;
          continue;
        }
        if ((char === '"' || char === "'") && !escaped) {
          inString = !inString;
        }
        escaped = char === "\\" && !escaped;
        if (inString) continue;

        if (char === "{" || char === "(" || char === "[") {
          delimiters.push({ char, line: lineNumber, column: columnIndex + 1 });
        } else if (char === "}" || char === ")" || char === "]") {
          const expected = char === "}" ? "{" : char === ")" ? "(" : "[";
          const opening = delimiters[delimiters.length - 1];
          if (!opening || opening.char !== expected) {
            markers.push({
              severity: monacoRef.current!.MarkerSeverity.Error,
              message: `Unexpected '${char}'.`,
              startLineNumber: lineNumber,
              startColumn: columnIndex + 1,
              endLineNumber: lineNumber,
              endColumn: columnIndex + 2,
            });
          } else {
            delimiters.pop();
          }
        }
      }

      const codeLine = line.trim();
      if (
        codeLine &&
        !codeLine.startsWith("#") &&
        !codeLine.endsWith(";") &&
        !codeLine.endsWith("{") &&
        !codeLine.endsWith("}") &&
        !codeLine.endsWith(",") &&
        !/^(?:if|else|for|while|switch|catch|do|try|namespace|template|class|struct|enum|public:|private:|protected:)\b/.test(codeLine)
      ) {
        const missingSemicolon =
          /\b(?:return|throw)\b/.test(codeLine) ||
          /\b(?:std::)?(?:cout|cerr|clog)\b/.test(codeLine) ||
          /^(?:auto|bool|char|double|float|int|long|short|unsigned|signed|void|std::[A-Za-z_][\w:<>,]*)\b/.test(codeLine);

        if (missingSemicolon) {
          markers.push({
            severity: monacoRef.current!.MarkerSeverity.Error,
            message: "Expected ';' at end of statement.",
            startLineNumber: lineNumber,
            startColumn: Math.max(model.getLineMaxColumn(lineNumber) - 1, 1),
            endLineNumber: lineNumber,
            endColumn: model.getLineMaxColumn(lineNumber),
          });
        }
      }
    });

    for (const opening of delimiters) {
      markers.push({
        severity: monacoRef.current.MarkerSeverity.Warning,
        message: `Unclosed '${opening.char}'.`,
        startLineNumber: opening.line,
        startColumn: opening.column,
        endLineNumber: opening.line,
        endColumn: opening.column + 1,
      });
    }

    monacoRef.current.editor.setModelMarkers(model, "lgtm-cpp-lint", markers);
  }

  function setCompilerDiagnostics(message: string) {
    if (!monacoRef.current || !editorRef.current) return;

    const model = editorRef.current.getModel();
    if (!model) return;

    const markers: MonacoEditor.IMarkerData[] = [];
    const pattern =
      /(?:^|\n)[^:\n]*:(\d+):(\d+):\s+(warning|fatal error|error):\s*(.+)/gi;

    for (const match of message.matchAll(pattern)) {
      const line = Number(match[1]);
      const column = Number(match[2]);
      const kind = match[3].toLowerCase();
      markers.push({
        severity:
          kind === "warning"
            ? monacoRef.current.MarkerSeverity.Warning
            : monacoRef.current.MarkerSeverity.Error,
        message: match[4].trim(),
        startLineNumber: line,
        startColumn: column,
        endLineNumber: line,
        endColumn: column + 1,
      });
    }

    monacoRef.current.editor.setModelMarkers(model, "lgtm-cpp-compiler", markers);
  }

  function jumpToFunction(line: number) {
    const editor = editorRef.current;
    if (!editor) return;
    editor.revealLineInCenter(line);
    editor.setPosition({ lineNumber: line, column: 1 });
    editor.focus();
  }

  function defineEditorTheme(monaco: Monaco) {
    monaco.editor.defineTheme("lgtm-dark", {
      base: "vs-dark",
      inherit: true,
      rules: [],
      colors: { "minimap.background": "#00000000" },
    });
  }

  const handleEditorMount: OnMount = (editor, monaco) => {
    monacoRef.current = monaco;
    editorRef.current = editor;

    monaco.languages.registerDocumentSymbolProvider("cpp", {
      provideDocumentSymbols(model: MonacoEditor.ITextModel) {
        return extractFunctions(model.getValue()).map((symbol) => {
          const line = model.getLineContent(symbol.line);
          return {
            name: symbol.name,
            kind: monaco.languages.SymbolKind.Function,
            range: {
              startLineNumber: symbol.line,
              startColumn: 1,
              endLineNumber: symbol.line,
              endColumn: line.length + 1,
            },
            selectionRange: {
              startLineNumber: symbol.line,
              startColumn: 1,
              endLineNumber: symbol.line,
              endColumn: line.length + 1,
            },
          };
        });
      },
    });

    monaco.languages.registerHoverProvider("cpp", {
      provideHover(model: MonacoEditor.ITextModel, position: IPosition) {
        const word = model.getWordAtPosition(position)?.word;
        const docs: Record<string, string> = {
          cout: "Writes formatted output to the standard output stream.",
          vector: "A dynamic array that manages a contiguous sequence of elements.",
          string: "The standard C++ text container.",
          main: "The program entry point. It returns an exit status to the operating system.",
        };

        if (!word || !docs[word]) return null;
        return {
          range: undefined,
          contents: [{ value: `**${word}**\n\n${docs[word]}` }],
        };
      },
    });

    monaco.languages.registerCompletionItemProvider("cpp", {
      provideCompletionItems(model: MonacoEditor.ITextModel, position: IPosition) {
        const word = model.getWordUntilPosition(position);
        const range = {
          startLineNumber: position.lineNumber,
          endLineNumber: position.lineNumber,
          startColumn: word.startColumn,
          endColumn: word.endColumn,
        };
        const items = [
          ["main", "int main() {\\n\\t${0}\\n\\treturn 0;\\n}", "C++ program entry point"],
          ["cout", "std::cout << ${1:value};", "Write to standard output"],
          ["vector", "std::vector<${1:type}> ${2:name};", "Standard dynamic array"],
          ["fori", "for (int ${1:i} = 0; ${1:i} < ${2:size}; ++${1:i}) {\\n\\t${0}\\n}", "Index-based loop"],
        ].map(([label, insertText, detail]) => ({
          label,
          kind: monaco.languages.CompletionItemKind.Snippet,
          insertText,
          insertTextRules: monaco.languages.CompletionItemInsertTextRule.InsertAsSnippet,
          detail,
          range,
        }));

        return { suggestions: items };
      },
    });

    setBasicDiagnostics(editor.getValue());

    editor.onDidChangeModelContent(() => {
      const model = editor.getModel();
      if (model) {
        monaco.editor.setModelMarkers(model, "lgtm-cpp-compiler", []);
      }

      // Monaco updates its undo and redo stacks only after announcing the change.
      queueMicrotask(() => {
        const currentModel = editor.getModel();
        setCanUndo(currentModel?.canUndo() ?? false);
        setCanRedo(currentModel?.canRedo() ?? false);
      });
    });
  };

  function runHistoryCommand(command: "undo" | "redo") {
    editorRef.current?.trigger("toolbar", command, null);
    editorRef.current?.focus();
  }

  useEffect(() => {
    const controller = new AbortController();
    async function configureEditor() {
      try {
        const response = await fetch("/api/editor-config", { signal: controller.signal });
        if (!response.ok) throw new Error("Could not load editor configuration.");
        const config: { monacoVsUrl?: unknown } = await response.json();
        if (typeof config.monacoVsUrl !== "string" || !config.monacoVsUrl.trim()) {
          throw new Error("Invalid Monaco editor URL.");
        }
        loader.config({ paths: { vs: config.monacoVsUrl } });
        await loader.init();
        if (controller.signal.aborted) return;
        setEditorReady(true);
      } catch (caughtError) {
        if (controller.signal.aborted) return;
        setEditorError(
          caughtError instanceof Error ? caughtError.message : "Could not load editor configuration."
        );
      }
    }
    void configureEditor();
    return () => controller.abort();
  }, []);

  useEffect(() => {
    if (!window.location.hash) return;

    const params = new URLSearchParams(window.location.hash.slice(1));
    const sharedId = params.get("share");
    const sharedCode = params.get("code");
    const sharedOutput = params.get("output");

    if (sharedId) {
      const controller = new AbortController();
      const frame = window.requestAnimationFrame(() => {
        setLoadingShared(true);
        void fetch(`/api/code/shares/${encodeURIComponent(sharedId)}`, { signal: controller.signal })
          .then(async (response) => {
            if (!response.ok) throw new Error("Could not load the shared snippet.");
            return await response.json() as { code: string; output: string; gatewayUrl: string };
          })
          .then((snippet) => {
            setCode(snippet.code);
            editorRef.current?.setValue(snippet.code);
            setOutput(snippet.output);
            setShareUrl(snippet.gatewayUrl);
            setHasResult(true);
          })
          .catch((caught: unknown) => {
            if (!controller.signal.aborted) {
              setError(caught instanceof Error ? caught.message : "Could not load the shared snippet.");
            }
          })
          .finally(() => {
            if (!controller.signal.aborted) setLoadingShared(false);
          });
      });
      return () => {
        window.cancelAnimationFrame(frame);
        controller.abort();
      };
    }

    const frame = window.requestAnimationFrame(() => {
      if (sharedCode) {
        const decoded = decodeShareValue(sharedCode);
        setCode(decoded);
        editorRef.current?.setValue(decoded);
      }
      if (sharedOutput) {
        setOutput(decodeShareValue(sharedOutput));
        setHasResult(true);
      }
    });

    return () => window.cancelAnimationFrame(frame);
  }, []);

  useEffect(() => {
    const timer = window.setTimeout(() => {
      setFunctions(extractFunctions(code));
      setBasicDiagnostics(code);
    }, 350);
    return () => window.clearTimeout(timer);
  }, [code]);

  useEffect(() => {
    if (!copied) return;
    const timer = window.setTimeout(() => setCopied(null), 1500);
    return () => window.clearTimeout(timer);
  }, [copied]);

  useEffect(() => {
    if (!pasteMenuOpen) return;
    const closeMenu = (event: PointerEvent | KeyboardEvent) => {
      const dismissed = event instanceof KeyboardEvent
        ? event.key === "Escape"
        : !pasteControlRef.current?.contains(event.target as Node);
      if (dismissed) setPasteMenuOpen(false);
    };
    // Capture phase, because the editor stops some events from bubbling.
    document.addEventListener("pointerdown", closeMenu, true);
    document.addEventListener("keydown", closeMenu, true);
    return () => {
      document.removeEventListener("pointerdown", closeMenu, true);
      document.removeEventListener("keydown", closeMenu, true);
    };
  }, [pasteMenuOpen]);

  async function runCode() {
    setRunning(true);
    setError("");
    setErrorOutput("");
    setErrorStderr("");
    setCopied(null);
    setClipboardNotice(null);
    setShareError("");
    setHasResult(false);
    setOutput("");
    setShareUrl("");
    if (editorRef.current) {
      const model = editorRef.current.getModel();
      if (model) {
        monacoRef.current?.editor.setModelMarkers(model, "lgtm-cpp-compiler", []);
      }
    }

    try {
      const response = await request(`/api/code/execute?uploadToIpfs=${uploadToIpfs}`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ langType: "C++", body: code }),
      });
      const text = await response.text();

      if (!response.ok) {
        const isProblem = response.headers.get("content-type")?.includes("application/problem+json");
        const problem = isProblem ? JSON.parse(text) as { detail?: string; output?: string; stderr?: string } : null;
        if (problem) {
          setErrorOutput(problem.output ?? "");
          setErrorStderr(problem.stderr ?? "");
          if (problem.stderr && editorRef.current?.getValue() === code) {
            setCompilerDiagnostics(problem.stderr);
          }
        }
        const message = problem ? problem.detail : text;
        throw new Error(message || "Compilation or execution failed.");
      }

      const model = editorRef.current?.getModel();
      if (model) {
        monacoRef.current?.editor.setModelMarkers(model, "lgtm-cpp-compiler", []);
      }
      const result = JSON.parse(text) as {
        output: string;
        gatewayUrl: string | null;
        ipfsError: string | null;
      };
      setOutput(result.output);
      setHasResult(true);
      setShareUrl(result.gatewayUrl ?? "");
      setShareError(result.ipfsError ?? "");
    } catch (caughtError) {
      const message =
        caughtError instanceof Error
          ? caughtError.message
          : "Compilation or execution failed.";
      setError(message);
    } finally {
      setRunning(false);
    }
  }

  async function shareResult() {
    setCopied(null);
    try {
      await writeClipboard(shareUrl);
      setShareError("");
      setCopied("share");
    } catch {
      setShareError("Could not copy the IPFS link. You can copy it below.");
    }
  }

  async function copyContents(panel: Panel, text: string) {
    setClipboardNotice(null);
    setCopied(null);
    try {
      await writeClipboard(text);
      setCopied(panel);
    } catch {
      setClipboardNotice({ panel, message: "Could not copy. Select the text and copy it manually." });
    }
  }

  async function pasteFromClipboard() {
    setPasteMenuOpen(false);
    setClipboardNotice(null);
    const editor = editorRef.current;
    const model = editor?.getModel();
    if (!editor || !model) return;

    const fail = (message: string) => setClipboardNotice({ panel: "code", message });
    // Browsers only let a page read the clipboard over HTTPS or on localhost.
    if (!navigator.clipboard?.readText) {
      fail("The Paste button needs HTTPS or localhost. Press Ctrl+V or ⌘V in the editor instead.");
      return;
    }

    let text: string;
    try {
      text = await navigator.clipboard.readText();
    } catch {
      fail("Could not read the clipboard. Allow access, or press Ctrl+V or ⌘V in the editor.");
      return;
    }
    if (!text) {
      fail("The clipboard has no text to paste.");
      return;
    }

    const ranges = pasteMode === "override" ? [model.getFullModelRange()] : editor.getSelections() ?? [];
    // Undo stops keep the paste as a single step that Ctrl+Z reverts.
    editor.pushUndoStop();
    editor.executeEdits("clipboard", ranges.map((range) => ({ range, text, forceMoveMarkers: true })));
    editor.pushUndoStop();
    const position = editor.getPosition();
    if (position) editor.revealPosition(position);
    editor.focus();
  }

  function copyCode() {
    void copyContents("code", editorRef.current?.getValue() ?? code);
  }

  // Undo and Redo shortcuts are Monaco's own. Copy and Paste get new ones, leaving Ctrl/⌘ C and V alone.
  function handleEditorShortcut(event: ReactKeyboardEvent) {
    if (!event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return;
    if (event.code !== "KeyC" && event.code !== "KeyV") return;
    if (!editorRef.current?.hasTextFocus()) return;

    // Stops Option+C and Option+V from typing "ç" and "√" on a Mac.
    event.preventDefault();
    event.stopPropagation();
    if (event.repeat) return;
    if (event.code === "KeyC") copyCode();
    else void pasteFromClipboard();
  }

  const outputText = running ? "" : error
    ? [error, errorOutput, errorStderr].filter(Boolean).join("\n\n")
    : hasResult ? output : "";

  return (
    <main className="workspace">
      <header className="topbar">
        <div className="brand">
          <Image
            className="brand-logo"
            src="/logo-transparent.png"
            alt="LGTM logo"
            width={384}
            height={256}
            priority
          />
          <div>
            <p className="eyebrow">LGTM Playground</p>
            <h1>C++ WebAssembly Runtime</h1>
          </div>
        </div>
        <div className="run-controls">
          <AccountControls />
          <div className="run-actions">
            <Link className="panel-button" href="/history">Share history</Link>
            <button
              className="panel-button ipfs-toggle"
              type="button"
              aria-label="Code sharing"
              aria-pressed={uploadToIpfs}
              onClick={() => setUploadToIpfs((enabled) => !enabled)}
              disabled={running}
            >
              Code sharing: {uploadToIpfs ? "On" : "Off"}
            </button>
            <button
              className="run-button"
              type="button"
              onClick={runCode}
              disabled={!editorReady || running || loadingShared}
            >
              {running ? <span className="spinner" aria-hidden="true" /> : null}
              {running ? "Running…" : "Run"}
            </button>
          </div>
          <span>{loadingShared ? "Loading shared snippet…" : uploadToIpfs
            ? "Successful runs are public on IPFS." : "IPFS upload is off."}</span>
        </div>
      </header>

      <section className="playground">
        <div className="panel editor-panel" onKeyDownCapture={handleEditorShortcut}>
          <div className="panel-header">
            <span>main.cpp</span>
            {functions.length > 0 ? (
              <select
                className="function-browser"
                aria-label="Browse functions"
                defaultValue=""
                onChange={(event) => {
                  const line = Number(event.target.value);
                  if (line) jumpToFunction(line);
                  event.target.value = "";
                }}
              >
                <option value="" disabled>
                  Functions ({functions.length})
                </option>
                {functions.map((symbol) => (
                  <option key={`${symbol.name}-${symbol.line}`} value={symbol.line}>
                    {symbol.name} · L{symbol.line}
                  </option>
                ))}
              </select>
            ) : null}
            <span className="language-pill">C++</span>
            <div className="panel-actions">
              <button
                className="panel-button"
                type="button"
                aria-label="Undo"
                aria-keyshortcuts={isMac ? "Meta+Z" : "Control+Z"}
                title="Undo"
                onClick={() => runHistoryCommand("undo")}
                disabled={!editorReady || !canUndo}
              >
                <CircularArrow />
                <kbd>{shortcuts.undo}</kbd>
              </button>
              <button
                className="panel-button"
                type="button"
                aria-label="Redo"
                aria-keyshortcuts={isMac ? "Shift+Meta+Z" : "Control+Y"}
                title="Redo"
                onClick={() => runHistoryCommand("redo")}
                disabled={!editorReady || !canRedo}
              >
                <CircularArrow mirrored />
                <kbd>{shortcuts.redo}</kbd>
              </button>
              <button
                className="panel-button copy-button"
                type="button"
                aria-label="Copy code"
                aria-keyshortcuts="Alt+C"
                title="Copy all the code"
                onClick={copyCode}
                disabled={!editorReady}
              >
                {copied === "code" ? "Copied ✓" : <>Copy <kbd>{shortcuts.copy}</kbd></>}
              </button>
              <div className="paste-control" ref={pasteControlRef}>
                <button
                  className="panel-button paste-action"
                  type="button"
                  aria-label="Paste"
                  aria-keyshortcuts="Alt+V"
                  title={`Paste mode: ${PASTE_MODES[pasteMode].label}`}
                  onClick={pasteFromClipboard}
                  disabled={!editorReady}
                >
                  Paste <kbd>{shortcuts.paste}</kbd>
                </button>
                <button
                  className="panel-button paste-toggle"
                  type="button"
                  aria-label="Choose paste mode"
                  aria-expanded={pasteMenuOpen}
                  onClick={() => setPasteMenuOpen((open) => !open)}
                  disabled={!editorReady}
                >
                  ▾
                </button>
                {pasteMenuOpen ? (
                  <div className="paste-menu">
                    {(Object.keys(PASTE_MODES) as PasteMode[]).map((mode) => (
                      <button
                        key={mode}
                        type="button"
                        aria-pressed={pasteMode === mode}
                        onClick={() => {
                          setPasteMode(mode);
                          setPasteMenuOpen(false);
                        }}
                      >
                        {PASTE_MODES[mode].label}
                        <span>{PASTE_MODES[mode].hint}</span>
                      </button>
                    ))}
                  </div>
                ) : null}
              </div>
            </div>
          </div>
          {clipboardNotice?.panel === "code" ? (
            <p className="clipboard-notice" role="alert">{clipboardNotice.message}</p>
          ) : null}
          {editorError ? (
            <div className="editor-status" role="alert">{editorError}</div>
          ) : !editorReady ? (
            <div className="editor-status" role="status">Loading editor…</div>
          ) : <Editor
            height="100%"
            language="cpp"
            theme="lgtm-dark"
            // The editor owns its text: feeding state back through `value` can overwrite newer typing.
            defaultValue={code}
            onChange={(value) => setCode(value ?? "")}
            beforeMount={defineEditorTheme}
            onMount={handleEditorMount}
            options={{
              fontSize: 14,
              readOnly: loadingShared,
              fontFamily: "var(--font-geist-mono)",
              minimap: { enabled: true, maxColumn: 80, scale: 1 },
              padding: { top: 18 },
              scrollBeyondLastLine: false,
              tabSize: 4,
              detectIndentation: true,
              insertSpaces: true,
              folding: true,
              foldingHighlight: true,
              foldingStrategy: "indentation",
              bracketPairColorization: { enabled: true },
              guides: {
                bracketPairs: true,
                indentation: true,
              },
              glyphMargin: true,
              lineNumbersMinChars: 3,
              renderLineHighlight: "all",
              hover: { delay: 300 },
              quickSuggestions: {
                other: true,
                comments: false,
                strings: true,
              },
              suggestOnTriggerCharacters: true,
              parameterHints: { enabled: true },
              stickyScroll: { enabled: true, maxLineCount: 5 },
              smoothScrolling: true,
            }}
          />}
        </div>

        <div className="panel output-panel">
          <div className="panel-header">
            <span>Output</span>
            <div className="panel-actions">
              {outputText ? (
                <button
                  className="panel-button copy-button"
                  type="button"
                  aria-label={copied === "output" ? "Output copied" : "Copy output"}
                  aria-live="polite"
                  onClick={() => copyContents("output", outputText)}
                >
                  {copied === "output" ? "Output copied ✓" : "Copy"}
                </button>
              ) : null}
              {shareUrl ? (
                <button
                  className="panel-button copy-button"
                  type="button"
                  aria-live="polite"
                  onClick={shareResult}
                >
                  {copied === "share" ? "Link copied ✓" : "Share"}
                </button>
              ) : null}
            </div>
          </div>
          {clipboardNotice?.panel === "output" ? (
            <p className="clipboard-notice" role="alert">{clipboardNotice.message}</p>
          ) : null}

          <div className="output-body" aria-live="polite">
            {running ? (
              <div className="loading-state">
                <span className="spinner large" aria-hidden="true" />
                <span>Compiling and executing…</span>
              </div>
            ) : error ? (
              <div className="error-output">
                <strong>Execution failed</strong>
                <pre>{error}</pre>
                {errorOutput ? <><strong>Standard output</strong><pre>{errorOutput}</pre></> : null}
                {errorStderr ? <><strong>Standard error</strong><pre>{errorStderr}</pre></> : null}
              </div>
            ) : hasResult ? (
              <div className="success-output">
                <span className="success-label">Success</span>
                <pre>{linkifyOutput(output)}</pre>
              </div>
            ) : (
              <div className="empty-output">
                Run the example to see output here.
              </div>
            )}
          </div>

          {shareError ? <p className="share-status share-error" role="alert">{shareError}</p> : null}
          {shareUrl ? (
            <>
              <p className="share-status" id="share-description">
                Public IPFS folder containing your source code (main.cpp) and its output (output.txt).
              </p>
              <a
                className="share-link"
                href={shareUrl}
                target="_blank"
                rel="noreferrer"
                aria-describedby="share-description"
              >
                {shareUrl}
              </a>
            </>
          ) : null}
        </div>
      </section>
      <footer className="footer">
        <span>LGTM / C++ WebAssembly</span>
        <span>Powered by Emscripten · WASI · Chicory</span>
      </footer>
    </main>
  );
}
