package com.kadambini.finance_tracker.categories;

import com.kadambini.finance_tracker.common.Api;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;

@RestController
@RequestMapping("/api/v1/categories")
class CategoryController {
    private final CategoryService service;

    CategoryController(CategoryService service) {
        this.service = service;
    }

    @GetMapping
    Api.Page<CategoryService.Item> list(Principal principal, @RequestParam(required = false) CategoryService.Kind type,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return service.list(Api.user(principal), type, page, size);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    CategoryService.Item create(Principal principal, @Valid @RequestBody CategoryService.Input input) {
        return service.create(Api.user(principal), input);
    }
}
