# GamoriteLogin 0.5.0

Sign in to Minecraft through a server-owned HTTPS page. Every player, including operators, verifies a Gamorite token on each login. The server owner maps community roles to LuckPerms groups for that connection.

## Player commands

- `/login` opens a private link. Check your Minecraft name on the page, enter the token from Gamorite's Connected apps and paste the one-time `/login confirm …` command back in the same session. Never paste your token into Minecraft.
- `/login -o` preselects your Gamorite display name when the owner allows it. The checkbox is on the page.
- `/gamorite` shows the login help and community link.
- `/gamorite status` privately shows your verified Gamorite username and active Gamorite groups on this server. It takes no player name. Before login it only prompts you to sign in. Manual ranks and groups that were never granted are excluded.
- `/unlink` signs you out and disconnects you. Your Minecraft name stays reserved to your Gamorite ID. Use a fresh login to return.

Sign-in checks the numeric Gamorite account ID. A replacement token for the same account works. A different account cannot take a reserved name. A first login to an unreserved name establishes the reservation. Protect existing players' names before opening registration on an established server.

## Standalone Paper setup

1. Start privately with Java 25, Paper, LuckPerms 5.5 and `GamoriteLogin-0.5.0.jar`. This plugin owns login on an existing offline-mode server. Keep online-mode servers online and avoid combining this with other login plugins.
2. Stop Paper. Copy `login/credentials.example.yml` to `plugins/GamoriteLogin/credentials.yml`. Set your app's `client-id` and `client-secret` privately. Set `override_username` to `false`, `true` or `optional`. This affects chat and the tab list on the login server. The Minecraft identity, overhead name and inventory stay unchanged.
3. In `plugins/GamoriteLogin/config.yml`, set the HTTPS origin, numeric community ID and your own role mappings. Example values below are placeholders.

```yaml
login-origin: 'https://login.example.com'
login-port: 18765
community-id: 12345
community: 'my-community'
role-groups:
  '123': vip
  supporter: member
auto-match-role-names: false
linked-group: ''
recheck-roles-seconds: 300
```

4. Point your hostname at the HTTPS proxy on the same host as Paper. Keep its loopback port private. Example Caddyfile

```
login.example.com {
    request_body {
        max_size 4KB
    }
    reverse_proxy 127.0.0.1:18765
}
```

5. Restart Paper. Create the mapped groups in LuckPerms and give them the permissions you want. Run `gamorite doctor` in the console. Try a harmless test permission first. Run `gamorite info Steve` in the server console after a test login. Check the actual group with `lp user Steve permission check example.perk`. Repeat after signing out and after removing the role.

## Check the setup

Run **`gamorite doctor`** in the login server's console after setup or `gamorite reload`. Players and in-game operators can't run diagnostics.

- **Credentials** checks the loaded Client ID and secret format without printing either value. A successful player verification since the last reload confirms acceptance. Run the command again after a test login if it reports unconfirmed.
- **Gamorite** checks the built-in verification endpoint asynchronously with an empty JSON object. It uses the loaded app credentials when available and never uses a player token. A validation response such as HTTP 422 proves reachability only. A refused request can also mean the service requires a player token.
- **HTTPS** checks certificate trust from the server and verifies that the configured URL reaches this instance's login page. Check DNS, proxy routing, loopback port and response headers if this fails. A local check cannot prove access from every player's network.
- **LuckPerms** lists missing linked and explicitly mapped groups on the server running the command. Check groups on each game server separately. Automatic name matches depend on the roles returned during a login.

## Customise login messages

Edit `plugins/GamoriteLogin/messages.yml` on the login server. It is created on startup. Change the keys you need, then run `gamorite reload` in the server console. For example

```yaml
brand: 'Harbour SMP'
accent: '#44dec4'
chat:
  login-link: '{accent}Join {brand}'
  signed-in: '&aWelcome {username}!'
  status-perks: '&bYour bonuses'
web:
  title: 'Welcome to Harbour'
  submit: 'Get confirmation code'
```

Chat templates accept Minecraft `&` colours, `{accent}`, `{brand}`, `{player}`, `{seconds}` and the verified `{username}`. Browser strings are plain text. The button and brand mark use the six-digit accent colour. The player identity check and token safety reminders remain visible. Missing keys use English defaults. An invalid file keeps the previous text and reports a warning. The bundled [messages.yml](login/res/messages.yml) lists every key.

## What determines perks

Each successful login uses the current response from Gamorite. Verified role IDs, role names and the community rank can match `role-groups`. Groups must exist in LuckPerms. With the default empty settings there are no grants. Owners can set `linked-group` for everyone who verifies, or explicitly enable automatic name matching. An empty mapping for a name suppresses automatic matching for that name.

Existing staff or manually assigned permissions stay independent. Gamorite adds only transient nodes and removes its own nodes on role withdrawal, disconnect or sign-out. No seven-day grants are created. Login fails if Gamorite cannot verify the account. A temporary outage during an established session keeps the last verified groups for that connection. A rejected token or changed identity ends the session.

While connected to the login server, roles are checked again at `recheck-roles-seconds`. Set `0` for login and console refresh only. Configure the interval according to your Gamorite app's limits. The plugin needs the token in memory while verifying and rechecking. Only use a trusted host. Disable command logging in spigot.yml (`commands.log: false`), proxy command logging and HTTP body logging. Revoke a token pasted into a command by mistake.

## Velocity networks only

Install the matching versions together. Keep the game servers private, accessible only through your proxy. Use [Velocity modern forwarding](https://docs.papermc.io/velocity/security/) with a protected forwarding secret.

| Location | Install |
| --- | --- |
| Velocity | `OceanCraftGate-1.3.0.jar` |
| First Paper server, named `hub` | LuckPerms, `GamoriteLogin-0.5.0.jar`, HTTPS setup above and `network-hub: true` |
| Each other Paper game server that needs perks | LuckPerms and `GamoriteRoles-0.5.0.jar` |

Create the mapped groups with the same names on the relevant servers. A shared database is optional. Keep app credentials only on the Hub. The Hub sends Velocity the selected groups and formatted private status and sign-out text for the connection. Game servers request just the groups. For `/gamorite status` the game server reports its active groups to Velocity, which replies privately to that player. They receive no player tokens. The receiver checks with Velocity every ten seconds and drops its grants if replies stop for about thirty seconds.

On a game server the connection keeps the Hub's last verified groups until disconnect or return to the Hub. Returning to the Hub requires a new login. Role changes on Gamorite while away from the Hub take effect on the next login. There is no background verification of disconnected players. `/unlink` also works on the proxy. Restart the network together after changing topology.

## Server console only

| Command | Action |
| --- | --- |
| `gamorite doctor` | Check the Gamorite connection, app credentials, HTTPS routing and local LuckPerms groups |
| `gamorite roles` | Show the owner's mappings |
| `gamorite info Steve` | Show the reservation and current verified roles on this server |
| `gamorite refresh Steve` or `gamorite refresh all` | Recheck active players on this login server |
| `gamorite reload` | Reload settings and cancel pending browser links |
| `gamorite release Steve confirm` | Permanently free a name after ownership recovery. Disconnect the player across the network first. The next verified login can claim their inventory. |

## Upgrading

- Install the matching Hub, proxy and game-server JARs together. Version 0.5.0 uses a new status message format with OceanCraftGate 1.3.0.
- Back up the old plugin folder and LuckPerms storage privately before upgrading. Old `accounts.yml` files migrate to Minecraft name and Gamorite ID only. Invalid or conflicting records stop new logins. Restore a valid backup and run `gamorite reload` if necessary.
- Old IP settings are ignored. Cached addresses, login times, tokens and role lists are removed from recognised account files. Old backups and key files stay under your control. Keep them private.
- Review old `role-groups`, `linked-group` and `auto-match-role-names` settings. Existing explicit settings remain effective.
- Previous network versions may have already saved temporary LuckPerms groups. Review them against `network-ranks.yml` with the server offline, or let those grants expire before reopening. The new version does not delete old database entries that could belong to staff.
- The old management and device-forget commands are retired. Test privately before reopening. Keep the login plugin and proxy gate enabled while the network is open.

## Building

Use JDK 25 and Bash. Put the Paper API and libraries including Gson, SnakeYAML and LuckPerms in `libs/paper/` and the Velocity server JAR in `libs/velocity/`. Run `bash ./build.sh` to build all three plugins in `dist/` and run the local tests. The build recreates `build/`. See [CONTRIBUTING.md](CONTRIBUTING.md) for the branch workflow.
