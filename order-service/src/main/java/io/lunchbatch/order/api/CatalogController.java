package io.lunchbatch.order.api;

import io.lunchbatch.order.api.Dtos.*;
import io.lunchbatch.order.service.CatalogService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class CatalogController {

    private final CatalogService catalog;

    public CatalogController(CatalogService catalog) {
        this.catalog = catalog;
    }

    @PostMapping("/restaurants")
    @ResponseStatus(HttpStatus.CREATED)
    public RestaurantResponse createRestaurant(@Valid @RequestBody CreateRestaurantRequest req) {
        var r = catalog.createRestaurant(req.name(), req.cuisine(),
                req.menu().stream().map(m -> new CatalogService.NewMenuItem(m.name(), m.priceCents())).toList());
        return RestaurantResponse.from(r, catalog.menuFor(r.getId()));
    }

    @GetMapping("/restaurants/{id}")
    public RestaurantResponse getRestaurant(@PathVariable long id) {
        return RestaurantResponse.from(catalog.getRestaurant(id), catalog.menuFor(id));
    }

    @PostMapping("/drops")
    @ResponseStatus(HttpStatus.CREATED)
    public DropResponse createDrop(@Valid @RequestBody CreateDropRequest req) {
        return DropResponse.from(catalog.createDrop(req.company(), req.officeAddress(), req.restaurantId(),
                req.deliveryDate(), req.cutoffAt(), req.capacity()));
    }

    @GetMapping("/drops/{id}")
    public DropResponse getDrop(@PathVariable long id) {
        return DropResponse.from(catalog.getDrop(id));
    }
}
