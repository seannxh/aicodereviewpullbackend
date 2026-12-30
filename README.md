# AI Code Reviewer — API

A GitHub App that reviews pull requests with Claude and posts findings as a pull request review.
Spring Boot 4, Java 21, PostgreSQL.

## How it works
1. GitHub sends a signed `pull_request` webhook.
2. The API checks the signature, the owner allowlist, the on/off switch, the daily limit and duplicates.
3. In the background it reads the diff with the App's installation token, skips generated files and asks Claude for
   structured findings.
4. It posts one review: findings on changed lines inline, the rest in the summary.

## API
| Method | Path | Notes |
|---|---|---|
| POST | `/api/webhooks/github` | HMAC-signed GitHub webhook |
| GET | `/api/auth/me` | signed-in user |
| POST | `/api/auth/logout` | CSRF protected |
| GET | `/api/reviews` | reviews for repositories you can read |
| GET | `/api/reviews/{id}` | one review with comments |
| GET | `/api/reviews/{id}/code` | lines around each finding, read live from GitHub and never stored |
| PUT | `/api/reviews/{id}/comments/{commentId}` | `{resolution}`: open, fixed or dismissed; needs write access |
| POST | `/api/reviews` | `{repository, prNumber}`; needs write access |
| GET | `/api/reviewer` | on/off state, per repository, and today's usage |
| PUT | `/api/reviewer` | `{on}`; needs an account in `ALLOWED_GITHUB_OWNERS` |
| GET, PUT | `/api/reviewer/rules` | `{instructions, minSeverity}` added to every review; owner only |
| PUT | `/api/reviewer/repositories` | `{repository, on}`; needs write access |

Sign in at `/oauth2/authorization/github`. State-changing calls send the `XSRF-TOKEN` cookie back as `X-XSRF-TOKEN`.

## Turning it off
The main switch covers every repository, and each repository also has its own. While either is off, webhooks and manual
requests start nothing, and a review that was already queued stops before Claude is called. The state is stored in
`reviewer_pauses` (created on startup), so it survives restarts. Pull requests opened while it is off are not reviewed
later; start those from the dashboard. To skip a single pull request, put `[skip review]` in its title.

## Security model
- Users only see reviews for repositories GitHub says they can read.
- Only repositories owned by `ALLOWED_GITHUB_OWNERS` are ever reviewed.
- No shared personal access token; secrets come from the environment.
- Diffs are treated as untrusted input to the model; source code is not logged.

## Run locally
```bash
cd code-review
docker compose up -d          # PostgreSQL
# export the variables in .env.example
./mvnw spring-boot:run
```

## Test
```bash
cd code-review && ./mvnw test   # H2 in memory; GitHub and Claude are faked
```

## Measuring review quality
`src/test/resources/eval` holds 21 small changes: 15 with one planted bug each, and 6 clean ones, some of which look
suspicious on purpose. Plain code grades the answers:

- **Caught:** a finding in the right file is about the planted bug.
- **Right line:** that finding is within 3 lines of it.
- **False alarms:** errors and warnings about anything else. They are listed, since one can be a real problem too.

Normal tests check the cases and the grading with made-up reviewers and never call Claude. The real run makes 21 paid
calls and is started by hand only: **Actions → Review quality (paid) → Run workflow** (needs a `CLAUDE_API_KEY`
repository secret), or on your own computer with `CLAUDE_API_KEY` set:
```bash
cd code-review && ./mvnw test -Dtest=PaidReviewEval -Deval.paid=yes
```

Deployment: [DEPLOY.md](DEPLOY.md).
