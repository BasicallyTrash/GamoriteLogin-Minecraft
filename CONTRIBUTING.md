# Working together

Use the repository's default branch as the base (`main` in the shared project, `stable` in the public distribution). Don't push to it directly.

1. Start from the latest default branch. Switch to it and run `git pull --ff-only`.
2. Make a branch: `git switch -c feature/short-name` (or `fix/short-name`)
3. Raise the version of each affected plugin in `login/res/plugin.yml`, `gate/res/velocity-plugin.json` or `roles/res/plugin.yml`. Keep the three compatible when changing the shared protocol.
4. Run `bash ./build.sh`. All tests must pass. For network changes, also test a Hub transfer, disconnect and fresh login with changed roles.
5. Push the branch and open a pull request into the default branch. Another contributor reviews it before it is merged.

## Never commit

`credentials.yml`, `accounts.yml`, `token.key`, `network-ranks.yml`, Velocity's `forwarding.secret`, databases, logs, tokens or player IP addresses. If a secret is ever committed, replace it on Gamorite straight away. Deleting it from the code isn't enough, because it stays in the history.
