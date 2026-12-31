#!/bin/bash
# One-off: the new image starts on an empty database and on one left by the live version, and opens what that version stored
set -euo pipefail
KEY=$(openssl rand -base64 32); export PGPASSWORD=localdev; P="psql -qAt -h localhost -U postgres"
python3 - <<'PY' &
from http.server import *
import json
class H(BaseHTTPRequestHandler):
    def do(self):
        self.rfile.read(int(self.headers.get('Content-Length') or 0))
        p=self.path
        b={"access_token":"gh-secret","token_type":"bearer","scope":""} if p=="/token" else {"id":7,"login":"alice","name":"Alice","avatar_url":""} if p=="/user" else {"permissions":{"pull":True,"push":True}}
        b=json.dumps(b).encode(); self.send_response(200); self.send_header("Content-Type","application/json"); self.send_header("Content-Length",str(len(b))); self.end_headers(); self.wfile.write(b)
    do_GET=do_POST=do
ThreadingHTTPServer(("",9000),H).serve_forever()
PY
start() { # image database key
  docker rm -f app >/dev/null 2>&1 || true
  docker run -d --name app --network host -m 512m -e PORT=8080 -e SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/$2 \
    -e SPRING_DATASOURCE_USERNAME=postgres -e SPRING_DATASOURCE_PASSWORD=localdev -e APP_PUBLIC_URL=http://app.test \
    -e ALLOWED_GITHUB_OWNERS=octo -e SESSION_COOKIE_SECURE=false -e GITHUB_WEBHOOK_SECRET=t -e GITHUB_CLIENT_ID=t \
    -e GITHUB_CLIENT_SECRET=t -e CLAUDE_API_KEY=t -e CLAUDE_BASE_URL=http://localhost:1 -e APP_GITHUB_API_URL=http://localhost:9000/ \
    -e SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_GITHUB_TOKEN_URI=http://localhost:9000/token \
    -e SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_GITHUB_USER_INFO_URI=http://localhost:9000/user \
    -e DATA_ENCRYPTION_KEY="$3" $1 >/dev/null
  for i in $(seq 90); do curl -sf localhost:8080/actuator/health >/dev/null && break; sleep 1; done
  curl -sf localhost:8080/actuator/health || { docker logs app | tail -60; exit 1; }
  echo " <- $1 on $2"; sleep 3; docker logs app 2>&1 | grep -E "WARN|ERROR|Migrating|Started Code|up to date|Findings are" || true
}
schema() { docker run --rm --network host -e PGPASSWORD postgres:18 pg_dump -s -h localhost -U postgres $1 | grep -v '^\\'; }
C="curl -s -b jar -c jar"
$P -c 'create database today' -c 'create database empty' codereview

start old today ""   # as live today, without a key
$P today -c "insert into reviews (id, repo_full_name, pr_number, status, created_at, summary) values ('r','octo/mine',1,'COMPLETE',now(),'plain summary'); insert into review_comments (id, review_id, posted_to_github, comment, suggestion, severity) values ('c','r',false,'plain comment','plain suggestion','error')"
start new today ""; start old today "$KEY"   # and once the key is set
$P today -c "select left(summary,9) from reviews"
S=$($C -o /dev/null -w '%{redirect_url}' localhost:8080/oauth2/authorization/github | sed 's/.*[?&]state=\([^&]*\).*/\1/')
$C -o /dev/null "localhost:8080/login/oauth2/code/github?code=x&state=$S"
$C localhost:8080/api/auth/me | grep -q alice && echo "signed in on the old version"
schema today > before.sql
start new today "$KEY"; schema today > after.sql
diff before.sql after.sql && echo "same tables"
$C localhost:8080/api/auth/me | grep -q alice && echo "still signed in on the new version"
R=$($C localhost:8080/api/reviews/r); for t in "plain summary" "plain comment" "plain suggestion"; do grep -q "$t" <<<"$R" || { echo "$R"; exit 1; }; done; echo "locked findings open"
start old today "$KEY"; $C localhost:8080/api/reviews/r | grep -q "plain comment" && echo "and going back to the old version works too"
start new empty "$KEY"; start new empty "$KEY"
schema empty | diff after.sql - && echo "an empty database gets the same tables"
docker stats --no-stream --format '{{.MemUsage}}' app
