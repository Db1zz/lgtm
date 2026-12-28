import { cp, mkdir } from "node:fs/promises";

const source = new URL("../node_modules/monaco-editor/", import.meta.url);
const target = new URL("../public/monaco/", import.meta.url);

await mkdir(target, { recursive: true });
await cp(new URL("min/vs/", source), new URL("vs/", target), { recursive: true });
await cp(new URL("LICENSE", source), new URL("LICENSE", target));
await cp(new URL("ThirdPartyNotices.txt", source), new URL("ThirdPartyNotices.txt", target));
