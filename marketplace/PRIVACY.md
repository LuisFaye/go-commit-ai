# Privacy Notice

Go Commit AI does not collect telemetry, analytics, account information, or usage statistics.

The plugin sends data only when the user explicitly clicks the generate action. The request contains the diff selected in the Commit tool window and the configured generation instructions.

In OpenAI-compatible API mode, the request is sent directly from the IDE to the endpoint configured by the user. The API key is stored through JetBrains PasswordSafe.

In Codex CLI mode, the plugin starts the locally installed official Codex CLI and passes the request through standard input. Codex runs ephemerally in an isolated read-only temporary directory. The plugin reuses the CLI's existing authentication but never reads, copies, or stores Codex credentials.

Requests do not pass through servers operated by the plugin vendor. The plugin does not automatically commit code.

The model provider may process request data according to its own terms and privacy policy. Users are responsible for choosing an appropriate provider and reviewing selected changes before sending them.

Contact: cyx8828@gmail.com
