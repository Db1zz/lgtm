import type { Metadata } from "next";
import { GeistSans } from "geist/font/sans";
import { GeistMono } from "geist/font/mono";
import { AccountProvider } from "./account-context";
import "./globals.css";

export const metadata: Metadata = {
  title: "LGTM — C++ WebAssembly Playground",
  description: "Write, compile, and execute C++ with WebAssembly.",
};

export default function RootLayout({ children }: LayoutProps<"/">) {
  return (
    <html
      lang="en"
      className={`${GeistSans.variable} ${GeistMono.variable} h-full antialiased`}
    >
      <body className="min-h-full flex flex-col"><AccountProvider>{children}</AccountProvider></body>
    </html>
  );
}
