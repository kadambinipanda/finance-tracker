package com.kadambini.finance_tracker.categories;

import com.kadambini.finance_tracker.common.Api;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class CategoryService {
    public enum Kind { INCOME, EXPENSE, SAVINGS }

    public record Input(@NotBlank @Size(max = 100) String name, @NotNull Kind type, Long parentId) {}

    public record Item(long id, String name, Kind type, Long parentId, boolean builtIn) {}

    private final CategoryRepository categories;

    CategoryService(CategoryRepository categories) {
        this.categories = categories;
    }

    public Item require(long user, long id) {
        var item = byIds(user, java.util.List.of(id)).get(id);
        if (item == null) {
            throw Api.missing("Category");
        }
        return item;
    }

    public Map<Long, Item> byIds(long user, Collection<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return categories.visibleByIds(user, ids).stream()
                .map(this::item).collect(Collectors.toMap(Item::id, entry -> entry));
    }

    Api.Page<Item> list(long user, Kind type, int page, int size) {
        Api.Page.offset(page, size);
        var result = categories.visible(user, type, PageRequest.of(page, size, Sort.by("name", "id")));
        return new Api.Page<>(result.map(this::item).getContent(), page, size, result.getTotalElements());
    }

    Item create(long user, Input input) {
        if (input.parentId() != null && require(user, input.parentId()).type() != input.type()) {
            throw Api.invalid("The parent category must have the same type.");
        }
        var category = new Category();
        category.userId = user;
        category.name = input.name().strip();
        category.type = input.type();
        category.parentId = input.parentId();
        try {
            return item(categories.saveAndFlush(category));
        } catch (DataIntegrityViolationException exception) {
            throw Api.conflict("A category already uses that name under this parent.");
        }
    }

    private Item item(Category category) {
        return new Item(category.id, category.name, category.type, category.parentId, category.userId == null);
    }
}
