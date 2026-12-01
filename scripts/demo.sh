#!/usr/bin/env bash
# End-to-end demo against `docker compose up`: create a restaurant and a drop, place orders,
# close ordering, then fetch the kitchen ticket the Go worker built.
set -euo pipefail
API=${API:-http://localhost:8080/api}
WORKER=${WORKER:-http://localhost:8090}

json() { python3 -c "import sys,json; print(json.load(sys.stdin)$1)"; }

restaurant=$(curl -sf -X POST "$API/restaurants" -H 'Content-Type: application/json' -d '{
  "name": "Tawla", "cuisine": "Mediterranean",
  "menu": [{"name": "Chicken Shawarma Bowl", "priceCents": 1450}, {"name": "Falafel Wrap", "priceCents": 1250}]}')
rid=$(echo "$restaurant" | json "['id']")
bowl=$(echo "$restaurant" | json "['menu'][0]['id']")
wrap=$(echo "$restaurant" | json "['menu'][1]['id']")

cutoff=$(python3 -c "import datetime as d; print((d.datetime.now(d.timezone.utc)+d.timedelta(hours=1)).strftime('%Y-%m-%dT%H:%M:%SZ'))")
drop=$(curl -sf -X POST "$API/drops" -H 'Content-Type: application/json' -d "{
  \"company\": \"Acme\", \"officeAddress\": \"1 Market St, San Francisco\", \"restaurantId\": $rid,
  \"deliveryDate\": \"${cutoff:0:10}\", \"cutoffAt\": \"$cutoff\", \"capacity\": 50}")
did=$(echo "$drop" | json "['id']")
echo "drop $did open until $cutoff"

order() {
  curl -sf -o /dev/null -w "%{http_code} " -X POST "$API/drops/$did/orders" \
    -H 'Content-Type: application/json' -H "Idempotency-Key: $1" \
    -d "{\"employeeEmail\": \"$2\", \"items\": [{\"menuItemId\": $3, \"quantity\": $4}]}"
}
order demo-key-0001 priya@acme.com "$bowl" 1
order demo-key-0002 amir@acme.com "$bowl" 2
order demo-key-0003 zoe@acme.com "$wrap" 1
order demo-key-0003 zoe@acme.com "$wrap" 1   # retry: 200, not a second order
echo

sleep 1   # let the outbox relay publish
curl -sf "$WORKER/drops/$did/stats"; echo
curl -sf -X POST "$API/drops/$did/close"; echo
sleep 2
curl -sf "$WORKER/drops/$did/ticket" | python3 -m json.tool
