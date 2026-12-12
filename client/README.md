# Explain-It frontend

React, TypeScript, and Vite power the public landing page, optional local
dashboard, and existing ZIP analysis workflow. The npm CLI is published;
check npm for available versions.

See the [local dashboard setup](../README.md#local-dashboard) for the required
loopback-bound Java server, project index, token, and Ollama configuration.
The dashboard is local-only and is not suitable for public multi-user hosting.

From `client`:

```powershell
npm ci
npm run build
npm run typecheck
npm run lint
node .\node_modules\vite\bin\vite.js --host=localhost --port=5173 --strictPort
```

The ZIP analyzer remains separate. It uploads archives to `VITE_API_URL`, which
defaults to `http://localhost:8080/api/explain`. Configure that value only for
an analysis server you trust. The dashboard always connects to the local
`http://127.0.0.1:8080/api/dashboard` API and does not send its token to the ZIP
analysis endpoint.
