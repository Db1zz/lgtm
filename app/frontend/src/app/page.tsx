"use client";

import Editor, { type Monaco, type OnMount } from "@monaco-editor/react";
import type { editor as MonacoEditor, IPosition } from "monaco-editor";
import Image from "next/image";
import { useEffect, useRef, useState } from "react";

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

function encodeShareValue(value: string) {
  return btoa(encodeURIComponent(value).replace(/%([0-9A-F]{2})/g, (_, hex) =>
    String.fromCharCode(parseInt(hex, 16))
  ));
}

function decodeShareValue(value: string) {
  const bytes = atob(value);
  return decodeURIComponent(
    Array.from(bytes, (character) =>
      `%${character.charCodeAt(0).toString(16).padStart(2, "0")}`
    ).join("")
  );
}

export default function Home() {
  const [code, setCode] = useState(EXAMPLE_CODE);
  const [output, setOutput] = useState("");
  const [error, setError] = useState("");
  const [running, setRunning] = useState(false);
  const [shareUrl, setShareUrl] = useState("");
  const [sharing, setSharing] = useState(false);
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
  };

  useEffect(() => {
    if (!window.location.hash) return;

    const params = new URLSearchParams(window.location.hash.slice(1));
    const sharedCode = params.get("code");
    const sharedOutput = params.get("output");

    const frame = window.requestAnimationFrame(() => {
      if (sharedCode) setCode(decodeShareValue(sharedCode));
      if (sharedOutput) setOutput(decodeShareValue(sharedOutput));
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

  async function runCode() {
    setRunning(true);
    setError("");
    setOutput("");
    setShareUrl("");
    if (editorRef.current) {
      const model = editorRef.current.getModel();
      if (model) {
        monacoRef.current?.editor.setModelMarkers(model, "lgtm-cpp-compiler", []);
      }
    }

    try {
      const response = await fetch("/api/code/execute", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ langType: "C++", body: code }),
      });
      const text = await response.text();

      if (!response.ok) {
        throw new Error(text || "Compilation or execution failed.");
      }

      const model = editorRef.current?.getModel();
      if (model) {
        monacoRef.current?.editor.setModelMarkers(model, "lgtm-cpp-compiler", []);
      }
      setOutput(text);
    } catch (caughtError) {
      const message =
        caughtError instanceof Error
          ? caughtError.message
          : "Compilation or execution failed.";
      setCompilerDiagnostics(message);
      setError(message);
    } finally {
      setRunning(false);
    }
  }

  async function copyText(text: string) {
    await navigator.clipboard.writeText(text);
  }

  async function shareResult() {
    setSharing(true);
    setError("");

    try {
      const ipfsResponse = await fetch("/api/share", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ code, output }),
      });

      if (ipfsResponse.ok) {
        const result = await ipfsResponse.json();
        setShareUrl(result.gatewayUrl);
        await copyText(result.gatewayUrl);
        return;
      }

      const params = new URLSearchParams({
        code: encodeShareValue(code),
        output: encodeShareValue(output),
      });
      const fallbackUrl = `${window.location.origin}${window.location.pathname}#${params}`;
      setShareUrl(fallbackUrl);
      await copyText(fallbackUrl);
    } catch {
      setError("Could not create a share link.");
    } finally {
      setSharing(false);
    }
  }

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
        <button
          className="run-button"
          type="button"
          onClick={runCode}
          disabled={running}
        >
          {running ? <span className="spinner" aria-hidden="true" /> : null}
          {running ? "Running…" : "Run"}
        </button>
      </header>

      <section className="playground">
        <div className="panel editor-panel">
          <div className="panel-header">
            <span>main.cpp</span>
            <div className="editor-actions">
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
            </div>
          </div>
          <Editor
            height="100%"
            language="cpp"
            theme="vs-dark"
            value={code}
            onChange={(value) => setCode(value ?? "")}
            onMount={handleEditorMount}
            options={{
              fontSize: 14,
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
          />
        </div>

        <div className="panel output-panel">
          <div className="panel-header">
            <span>Output</span>
            {output ? (
              <button
                className="share-button"
                type="button"
                onClick={shareResult}
                disabled={sharing}
              >
                {sharing ? "Sharing…" : "Share"}
              </button>
            ) : null}
          </div>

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
              </div>
            ) : output ? (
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

          {shareUrl ? (
            <a className="share-link" href={shareUrl} target="_blank" rel="noreferrer">
              {shareUrl}
            </a>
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
