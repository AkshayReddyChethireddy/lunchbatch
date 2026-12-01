package dispatch

import (
	"strings"
	"testing"
)

const samplePayload = `{
  "batchId": 7, "dropId": 3, "company": "Acme", "officeAddress": "1 Market St",
  "restaurantId": 2, "deliveryDate": "2026-12-02", "orderCount": 2, "mealCount": 3, "totalCents": 4200,
  "prepList": [{"menuItemId": 10, "name": "Falafel Bowl", "quantity": 1},
               {"menuItemId": 11, "name": "Chicken Shawarma", "quantity": 2}],
  "labels": [{"orderId": 2, "employeeEmail": "zoe@acme.com", "itemName": "Falafel Bowl", "seq": 1},
             {"orderId": 1, "employeeEmail": "amir@acme.com", "itemName": "Chicken Shawarma", "seq": 1},
             {"orderId": 1, "employeeEmail": "amir@acme.com", "itemName": "Chicken Shawarma", "seq": 2}]
}`

func TestBuildTicketGroupsBagsPerEmployee(t *testing.T) {
	b, err := ParseBatchCreated([]byte(samplePayload))
	if err != nil {
		t.Fatal(err)
	}
	ticket := BuildTicket(b)

	if len(ticket.Bags) != 2 || ticket.Bags[0].EmployeeEmail != "amir@acme.com" {
		t.Fatalf("bags not grouped/sorted: %+v", ticket.Bags)
	}
	if got := ticket.Bags[0].Labels; len(got) != 2 || !strings.HasSuffix(got[1], "2/2") {
		t.Fatalf("unexpected labels: %v", got)
	}
	if ticket.PrepList[0].Name != "Chicken Shawarma" {
		t.Fatalf("prep list should start with the largest item, got %+v", ticket.PrepList)
	}
}

func TestParseBatchCreatedRejectsInconsistentCounts(t *testing.T) {
	bad := strings.Replace(samplePayload, `"mealCount": 3`, `"mealCount": 4`, 1)
	if _, err := ParseBatchCreated([]byte(bad)); err == nil {
		t.Fatal("expected inconsistency error")
	}
}

func TestParseBatchCreatedRejectsMissingIDs(t *testing.T) {
	if _, err := ParseBatchCreated([]byte(`{"mealCount":0}`)); err == nil {
		t.Fatal("expected error for missing ids")
	}
}

func TestBuildTicketEmptyBatch(t *testing.T) {
	ticket := BuildTicket(BatchCreated{BatchID: 1, DropID: 1})
	if len(ticket.Bags) != 0 || ticket.MealCount != 0 {
		t.Fatalf("expected empty ticket, got %+v", ticket)
	}
}
