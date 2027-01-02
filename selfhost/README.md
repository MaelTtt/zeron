# Your own Zeron server

Sync your devices through a machine you own, with no Zeron account. The server
listens only on its Tailscale or Headscale address and accepts only its own
token.

## Set up the server

On a Linux machine that is already on your tailnet, with Node 22 or newer, git,
and a systemd user session:

```bash
curl -fsSL https://raw.githubusercontent.com/MaelTtt/zeron/main/selfhost/install.sh | bash
```

It installs to `~/zeron-edge`, starts `zeron-edge.service`, and writes the link
to `~/.zeron/selfhost.json`. You can run it again at any time: it keeps the
token and the synced data.

## Link your devices

**Linux computer.** Install Zeron, then link it over SSH:

```bash
curl -fsSL https://raw.githubusercontent.com/MaelTtt/zeron/main/edge/src/install.sh | sh
zeron link johnny@silverhand.ts.internal
```

In the desktop app, use "Use my own server" on the first screen or in
Settings > Account.

**Android.** Install the APK from the
[latest release](https://github.com/MaelTtt/zeron/releases/latest), then run
`zeron pair` on a linked computer and scan the QR code. If your camera app
doesn't open it, run `zeron pair --url` and paste the link in the app under
"Use my own server". The link contains the token, so treat it like a password.

If the official Zeron app is installed, uninstall it first. Android doesn't
replace an app with one signed by another key.

**The server itself** can run agents too: install Zeron on it as above. It
already has the link.

`zeron unlink` takes a computer off the server. Its sessions stay on the server.

## Notifications on the phone

Tap the bell in a chat, or hold a chat in the list and tap "Notify me". The
phone then tells you when that chat asks something or finishes. "Turn off", on
the list or in the ongoing notification, stops all of them.

Google's push service only works with Zeron's own server, so the phone asks yours
instead. Half a minute after you leave the app it closes its connections and
leaves one request open, which the server answers only when a chat with a bell
has something to say. The rest of the time the phone can sleep. This needs the
server to be up to date; with an older one the phone stays connected, which uses
much more battery. It has three effects:

- A small ongoing notification shows while a bell is on.
- The phone has to stay on the tailnet.
- Zeron asks to be left out of battery optimization. Some phone makers have an
  extra battery setting that also needs turning off for Zeron.

## Updates

A push to `main` builds one release for everything:

| What | How it updates |
| --- | --- |
| Linux computers | The app and the service update themselves. `zeron update` does it now. |
| Server | Checks every 30 minutes. `~/zeron-edge/update.sh` does it now. |
| Android | The app says when a version is ready; tap Download, then install. |

The server backs up its data before each update and goes back to the previous
version if the new one doesn't start.

Each day, the `fork sync` workflow merges a new upstream release if there is
one, which publishes a release here. When the merge has conflicts it opens an
issue instead. To do it by hand:

```bash
scripts/fork/sync.sh
git push
```

Version `0.3.4002` is the second build of this fork on upstream `0.3.40`.

## The token

The token in `~/.zeron/selfhost.json` gives full access to your sessions and,
through them, to the files on your linked machines.

It also names the workspace. A new token starts a new, empty workspace, and the
sessions of the old one no longer show. Change it only if it leaked.

## Restore a backup

The last five copies of the synced data are in `~/zeron-edge/backups`:

```bash
cd ~/zeron-edge
systemctl --user stop zeron-edge
mv data data.old
tar -xzf backups/<file>.tgz
systemctl --user start zeron-edge
```

## Known limits

- Traffic is plain HTTP. That is safe only inside the tailnet, so don't expose
  the port to your LAN or the internet.
- Cloud machines and billing need Zeron's own servers.
- Publishing a plugin you signed needs a zeron.sh sign-in. The engine logs
  `signing key not registered yet error=StepUp`, which is harmless.
- The engine needs ALSA. If it stops with `libasound.so.2: cannot open shared
  object file`, run `sudo apt install libasound2t64`.
