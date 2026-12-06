import path from "node:path";
import { fileURLToPath } from "node:url";
import tailwindcss from "@tailwindcss/vite";
import react from "@vitejs/plugin-react";
import { defineConfig } from "vite";
import { viteSingleFile } from "vite-plugin-singlefile";

const directory = path.dirname(fileURLToPath(import.meta.url));
export default defineConfig({
  base: "/MeloX-Watch/watch/",
  envDir: false,
  envPrefix: [],
  plugins: [react(), tailwindcss(), viteSingleFile()],
  build: { sourcemap: false },
  server: { host: "localhost", strictPort: true },
  preview: { host: "localhost", strictPort: true },
  resolve: { alias: { "@": path.resolve(directory, "src") } },
});
