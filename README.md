# AI Code Reviewer — API

A GitHub App that reviews pull requests with Claude and posts findings as a pull request review.
Spring Boot 4, Java 21, PostgreSQL.

## How it works
1. GitHub sends a signed `pull_request` webhook.
2. The API checks the signature, the owner allowlist, the daily limit and duplicates.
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
| POST | `/api/reviews` | `{repository, prNumber}`; needs write access |

Sign in at `/oauth2/authorization/github`. State-changing calls send the `XSRF-TOKEN` cookie back as `X-XSRF-TOKEN`.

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

Deployment: [DEPLOY.md](DEPLOY.md).
