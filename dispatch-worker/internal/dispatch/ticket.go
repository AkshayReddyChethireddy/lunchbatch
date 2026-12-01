// Package dispatch turns order-service events into kitchen tickets and live drop stats.
package dispatch

import (
	"encoding/json"
	"fmt"
	"sort"
)

// PrepItem is one line of the restaurant's aggregated prep list.
type PrepItem struct {
	MenuItemID int64  `json:"menuItemId"`
	Name       string `json:"name"`
	Quantity   int    `json:"quantity"`
}

// MealLabel identifies one individually packed meal.
type MealLabel struct {
	OrderID       int64  `json:"orderId"`
	EmployeeEmail string `json:"employeeEmail"`
	ItemName      string `json:"itemName"`
	Seq           int    `json:"seq"`
}

// BatchCreated is the payload the order service emits when a drop's cutoff passes.
type BatchCreated struct {
	BatchID       int64       `json:"batchId"`
	DropID        int64       `json:"dropId"`
	Company       string      `json:"company"`
	OfficeAddress string      `json:"officeAddress"`
	RestaurantID  int64       `json:"restaurantId"`
	DeliveryDate  string      `json:"deliveryDate"`
	OrderCount    int         `json:"orderCount"`
	MealCount     int         `json:"mealCount"`
	TotalCents    int         `json:"totalCents"`
	PrepList      []PrepItem  `json:"prepList"`
	Labels        []MealLabel `json:"labels"`
}

// Bag is everything packed for one employee, so the driver hands over one bag per person.
type Bag struct {
	EmployeeEmail string   `json:"employeeEmail"`
	Labels        []string `json:"labels"`
}

// KitchenTicket is what the restaurant and the driver work from.
type KitchenTicket struct {
	BatchID       int64      `json:"batchId"`
	DropID        int64      `json:"dropId"`
	RestaurantID  int64      `json:"restaurantId"`
	Company       string     `json:"company"`
	OfficeAddress string     `json:"officeAddress"`
	DeliveryDate  string     `json:"deliveryDate"`
	MealCount     int        `json:"mealCount"`
	OrderCount    int        `json:"orderCount"`
	TotalCents    int        `json:"totalCents"`
	PrepList      []PrepItem `json:"prepList"`
	Bags          []Bag      `json:"bags"`
}

// ParseBatchCreated decodes and sanity-checks a BatchCreated payload.
func ParseBatchCreated(payload []byte) (BatchCreated, error) {
	var b BatchCreated
	if err := json.Unmarshal(payload, &b); err != nil {
		return b, fmt.Errorf("decode BatchCreated: %w", err)
	}
	if b.BatchID <= 0 || b.DropID <= 0 {
		return b, fmt.Errorf("BatchCreated missing batchId/dropId")
	}
	prepTotal := 0
	for _, p := range b.PrepList {
		prepTotal += p.Quantity
	}
	if prepTotal != b.MealCount || len(b.Labels) != b.MealCount {
		return b, fmt.Errorf("batch %d inconsistent: mealCount=%d prepList=%d labels=%d",
			b.BatchID, b.MealCount, prepTotal, len(b.Labels))
	}
	return b, nil
}

// BuildTicket groups meal labels into one bag per employee, sorted for a predictable hand-off order.
func BuildTicket(b BatchCreated) KitchenTicket {
	byEmployee := map[string][]MealLabel{}
	for _, l := range b.Labels {
		byEmployee[l.EmployeeEmail] = append(byEmployee[l.EmployeeEmail], l)
	}
	emails := make([]string, 0, len(byEmployee))
	for e := range byEmployee {
		emails = append(emails, e)
	}
	sort.Strings(emails)

	bags := make([]Bag, 0, len(emails))
	for _, e := range emails {
		labels := byEmployee[e]
		sort.SliceStable(labels, func(i, j int) bool {
			if labels[i].OrderID != labels[j].OrderID {
				return labels[i].OrderID < labels[j].OrderID
			}
			return labels[i].Seq < labels[j].Seq
		})
		text := make([]string, len(labels))
		for i, l := range labels {
			text[i] = fmt.Sprintf("%s | %s | %s | %d/%d", b.Company, e, l.ItemName, i+1, len(labels))
		}
		bags = append(bags, Bag{EmployeeEmail: e, Labels: text})
	}

	prep := append([]PrepItem(nil), b.PrepList...)
	sort.SliceStable(prep, func(i, j int) bool {
		if prep[i].Quantity != prep[j].Quantity {
			return prep[i].Quantity > prep[j].Quantity // biggest prep first
		}
		return prep[i].Name < prep[j].Name
	})

	return KitchenTicket{
		BatchID: b.BatchID, DropID: b.DropID, RestaurantID: b.RestaurantID,
		Company: b.Company, OfficeAddress: b.OfficeAddress, DeliveryDate: b.DeliveryDate,
		MealCount: b.MealCount, OrderCount: b.OrderCount, TotalCents: b.TotalCents,
		PrepList: prep, Bags: bags,
	}
}
