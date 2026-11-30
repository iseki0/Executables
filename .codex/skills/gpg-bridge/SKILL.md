---
name: gpg-bridge
description: Sign Git commits or tags from Codex Cloud with a user's Windows GnuPG key through the supplied gpg-bridge program and Tailscale VPN.
---

# gpg-bridge

Use this skill when the user wants a Codex Cloud task to sign Git commits or tags with a GnuPG key kept on their Windows PC, using the supplied `gpg-bridge` 0.1.0 program over Tailscale. It does not apply to ordinary local GPG setup or general remote agent forwarding.

## Setup and use

1. Ask the user to run the Windows server from a terminal under the Windows account that owns the key. They should use the supplied `bin/windows-x86_64/gpg-bridge.exe serve` in the extracted release directory. Keep the default per-signature confirmation and run it in the foreground; do not run it as SYSTEM or install a service. The server selects a signing identity and prints a temporary `gpgbridge:v1:...` connection string.
2. Have the user expose the server with Tailscale Serve (`tailscale serve --bg 17389`) and configure the Codex Cloud task's Tailscale VPN access. The default server listens only on localhost. Keep Tailscale access limited to the intended task. Do not enable Funnel, change VPN or firewall policy, install VPN software, or use `--auto-approve` unless the user explicitly chooses that option.
3. Use the skill asset `assets/gpg-bridge-linux-x86_64`. set execute permission. The client is statically linked for Linux x86_64; do not use it on other architectures or operating systems.
4. In the target repository, run the client’s interactive `connect` command and let the user enter the temporary connection string directly at its prompt. Never put the string in a shell command, environment variable, repository file, log, or commit. It is temporary signing authority. Do not copy it into chat history or other persistent storage.
5. Check `gpg-bridge status` and the repository's Git signing configuration. The connection changes only the current repository's signing setup and keeps prior values for `disconnect` to restore. Review the exact staged diff and commit or tag message before signing. Keep the server's per-signature confirmation enabled so the user approves each signing request on Windows.
6. After an authorized commit or tag, verify it with `git verify-commit HEAD` or `git verify-tag <tag>`. When the requested signing work is done, run `gpg-bridge disconnect` in that repository and tell the user to stop the Windows server with Ctrl+C. Disconnect removes the local credential and restores prior Git settings. If the user asks to keep the session for more work, leave it connected only for that stated scope and remind them to disconnect afterward.

## Boundaries

- Never request, export, copy, or store private keys or GPG passphrases. Private-key operations and Pinentry remain on the Windows PC.
- Do not use `--allow-data` for arbitrary signing payloads. The program's Git commit/tag checks reduce accidental misuse but do not prove repository ownership or that the user approved the code.
- If VPN routing is unavailable, stop and explain that the user must configure the approved VPN path. Do not silently fall back to a public Funnel endpoint.

