# Paseo Drive development

Read DEVELOPMENT.md, PROTOCOL.md and VOICE.md first. Keep findings, limitations and verification evidence current.

- Keep Android-specific lifecycle and audio code separate from the Kotlin protocol client and conversation logic. Use the pinned upstream schemas as the compatibility reference.
- Keep prompts bound to one host and agent. Require explicit one-time confirmation and never replay after disconnection. No approval, tool execution, deployment or permission RPCs.
- Keep credentials and ideas in Vault. Never log prompts, passwords, private URLs or reply text. Use the loopback mock for testing.
- Preserve platform safety controls. Check Google's category documentation before considering car-facing components.
- Run ./gradlew testDebugUnitTest lintDebug assembleDebug. Verify the APK with apksigner. Exercise a parked device or emulator separately and record untested cases honestly.
- Keep signing keys, local.properties, generated models and APKs out of Git. Obtain explicit authorization before pushing or contacting live daemons.
