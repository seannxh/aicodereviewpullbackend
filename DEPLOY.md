# Deploying the AI code reviewer

| Piece | Host |
|---|---|
| API (this repo) | Render, Docker web service (`render.yaml`) |
| Database | Neon (free PostgreSQL) |
| Web app | Vercel (frontend repo), which proxies `/api`, `/oauth2` and `/login` to Render |

The browser only ever talks to the Vercel address, so session cookies are first-party and no CORS is needed.
GitHub webhooks go straight to Render.

## 1. Database (Neon)
Create a project at neon.tech and open **Connect**. Build:

- `SPRING_DATASOURCE_URL` = `jdbc:postgresql://<host>/<database>?sslmode=require`
- `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` = from the same screen

## 2. API (Render)
**New → Blueprint**, choose this repository, branch `main`, then fill in:

| Variable | Value |
|---|---|
| `SPRING_DATASOURCE_*` | step 1 |
| `APP_PUBLIC_URL` | the Vercel address, no trailing slash |
| `ALLOWED_GITHUB_OWNERS` | your GitHub username (comma separated for more). **Empty means nothing is reviewed** |
| `GITHUB_APP_ID` | GitHub → Settings → Developer settings → GitHub Apps → your app |
| `GITHUB_PRIVATE_KEY` | same page → **Generate a private key**, paste the whole `.pem` file |
| `GITHUB_WEBHOOK_SECRET` | a long random string; use the same value in step 3 |
| `GITHUB_CLIENT_ID`, `GITHUB_CLIENT_SECRET` | same app page → client id, **Generate a new client secret** |
| `DATA_ENCRYPTION_KEY` | 32 random bytes: `openssl rand -base64 32`. Keep a copy somewhere safe: without it the stored findings can never be read again |
| `CLAUDE_API_KEY` | console.anthropic.com → API keys (needs credit) |

Check `https://<service>.onrender.com/actuator/health` returns `{"status":"UP"}`.

## 3. GitHub App settings
- **Webhook URL:** `https://<service>.onrender.com/api/webhooks/github`
- **Webhook secret:** the value of `GITHUB_WEBHOOK_SECRET`
- **Callback URL:** `<APP_PUBLIC_URL>/login/oauth2/code/github`
- **Client id:** must be the GitHub App's own (it starts with `Iv`), not a classic OAuth app's, which would need the
  far wider `repo` scope
- **Repository permissions:** Pull requests: read and write; Contents: read-only; Metadata: read-only
- **Subscribe to events:** Pull request

## 4. Web app (Vercel)
See the frontend repository's `DEPLOY.md`. Put the Render address into its `vercel.json`.

## Free tier caveat: webhooks
A free Render service sleeps after about 15 minutes without traffic and takes around a minute to wake.
GitHub gives up on a webhook after 10 seconds and does not retry on its own, so a pull request opened while the
service sleeps may not be reviewed. Options: use a paid instance, ping `/actuator/health` every few minutes with an
uptime monitor, redeliver from the App's **Advanced → Recent deliveries**, or start the review from the dashboard.

## Cost
Each review is billed by the Claude API. `DAILY_REVIEW_LIMIT` caps reviews per day. `CLAUDE_MODEL=claude-sonnet-5-5`
costs less per review than the default.
