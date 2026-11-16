interface ImportMetaEnv {
  /** Where an admin logs in to AgentPass. Set by vite.config.ts from AGENTPASS_URL unless given. */
  readonly VITE_AGENTPASS_LOGIN_URL?: string
}

interface ImportMeta {
  readonly env: ImportMetaEnv
}
