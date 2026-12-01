package io.lunchbatch.order.service;

import io.lunchbatch.order.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

@Service
public class CatalogService {

    public record NewMenuItem(String name, int priceCents) {
    }

    private final RestaurantRepository restaurants;
    private final MenuItemRepository menuItems;
    private final LunchDropRepository drops;
    private final Clock clock;

    public CatalogService(RestaurantRepository restaurants, MenuItemRepository menuItems,
                          LunchDropRepository drops, Clock clock) {
        this.restaurants = restaurants;
        this.menuItems = menuItems;
        this.drops = drops;
        this.clock = clock;
    }

    @Transactional
    public Restaurant createRestaurant(String name, String cuisine, List<NewMenuItem> menu) {
        Restaurant r = restaurants.save(new Restaurant(name, cuisine));
        menu.forEach(m -> menuItems.save(new MenuItem(r.getId(), m.name(), m.priceCents())));
        return r;
    }

    @Transactional(readOnly = true)
    public Restaurant getRestaurant(long id) {
        return restaurants.findById(id).orElseThrow(() -> new NotFoundException("restaurant " + id + " not found"));
    }

    @Transactional(readOnly = true)
    public List<MenuItem> menuFor(long restaurantId) {
        return menuItems.findByRestaurantIdOrderById(restaurantId);
    }

    @Transactional
    public LunchDrop createDrop(String company, String officeAddress, long restaurantId,
                                LocalDate deliveryDate, Instant cutoffAt, int capacity) {
        getRestaurant(restaurantId);
        if (!cutoffAt.isAfter(Instant.now(clock))) {
            throw new InvalidRequestException("cutoffAt must be in the future");
        }
        return drops.save(new LunchDrop(company, officeAddress, restaurantId, deliveryDate, cutoffAt, capacity));
    }

    @Transactional(readOnly = true)
    public LunchDrop getDrop(long id) {
        return drops.findById(id).orElseThrow(() -> new NotFoundException("drop " + id + " not found"));
    }
}
