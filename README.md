# GojoGem plugin (Paper 1.21.4+)

## Build the jar
**Option A, no installs (GitHub):**
1. Make a free GitHub account and a new repository.
2. Upload everything in this folder (keep the folder structure, including `.github`).
3. Open the **Actions** tab -> "Build GojoGem" -> click the finished run -> download **GojoGem** (it contains GojoGem.jar).

**Option B, on your PC:** install JDK 21 and Maven, open a terminal in this folder, run `mvn package`.
The jar is `target/GojoGem.jar`.

## Install
1. Server must be **Paper 1.21.4 or newer**.
2. Put `GojoGem.jar` in the server's `plugins` folder, restart.
3. Make sure the GojoPack resource pack is set up in server.properties.

## Use
- `/gojogem give 1` or `/gojogem give 2` gives you a gem (add a player name to give it to someone else). OP only.
- `/gojogem reload` reloads `plugins/GojoGem/config.yml`.

| Input | Ability |
|---|---|
| Left click (gem in main hand) | Hollow Purple (1s charge) |
| Shift + left click in the air (gem anywhere in inventory) | Hollow Purple |
| Right click (gem in main hand) | Limitless Blink |
| Shift + double right click (gem in main or offhand) | Domain Expansion |
