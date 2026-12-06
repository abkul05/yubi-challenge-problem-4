import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

// The production build lands in the Spring Boot static resources, so the JAR
// serves it without Node at runtime: src/main/resources/static/dashboard.html
// + assets/*. The folder holds only build output, so it is emptied first and
// stale hashed bundles never ship. `npm run dev` proxies the API to `make serve`.
export default defineConfig({
  plugins: [react()],
  base: "/",
  build: {
    outDir: "../src/main/resources/static",
    emptyOutDir: true,
    assetsDir: "assets",
    rollupOptions: { input: "dashboard.html" },
    chunkSizeWarningLimit: 900,
  },
  server: {
    port: 5173,
    proxy: { "/v1": "http://localhost:8000", "/healthz": "http://localhost:8000" },
  },
});
