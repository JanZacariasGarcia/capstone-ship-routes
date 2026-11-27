import react from "@vitejs/plugin-react"
import { defineConfig } from "vite"

// VITE_API_URL is read from the repository-root .env (envDir), defaulting to localhost:8080.
export default defineConfig({
  plugins: [react()],
  envDir: "..",
  server: { port: 5173 },
  // MapLibre 6 loads its worker from a file next to its own module; pre-bundling breaks that path.
  optimizeDeps: { exclude: ["maplibre-gl"] },
  build: { outDir: "dist", sourcemap: false, chunkSizeWarningLimit: 2500 },
})
