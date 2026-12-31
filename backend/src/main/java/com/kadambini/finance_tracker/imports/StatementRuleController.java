package com.kadambini.finance_tracker.imports;

import com.kadambini.finance_tracker.categories.CategoryService.Kind;
import com.kadambini.finance_tracker.common.Api;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/v1/imports/statement/rules")
class StatementRuleController {
    private final StatementRuleService rules;
    private final PastCategoryRuleService pastCategories;

    StatementRuleController(StatementRuleService rules, PastCategoryRuleService pastCategories) {
        this.rules = rules;
        this.pastCategories = pastCategories;
    }

    @GetMapping
    List<StatementRuleService.Rule> list(Principal principal) {
        return rules.list(Api.user(principal));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    StatementRuleService.Rule create(Principal principal, @Valid @RequestBody StatementRuleService.Input input) {
        return rules.create(Api.user(principal), input);
    }

    @PutMapping("/{id}")
    StatementRuleService.Rule update(Principal principal, @PathVariable long id, @Valid @RequestBody StatementRuleService.Input input) {
        return rules.update(Api.user(principal), id, input);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(Principal principal, @PathVariable long id) {
        rules.delete(Api.user(principal), id);
    }

    @PostMapping("/expense-starters")
    Added addExpenseStarters(Principal principal) {
        return new Added(rules.addExpenseStarters(Api.user(principal)));
    }

    @GetMapping("/past-expenses")
    PastCategoryRuleService.Preview previewPastExpenses(Principal principal,
            @RequestParam(defaultValue = "false") boolean includeCategorized) {
        return pastCategories.preview(Api.user(principal), Kind.EXPENSE, includeCategorized);
    }

    @PostMapping("/past-expenses")
    PastCategoryRuleService.Result applyPastExpenses(Principal principal, @Valid @RequestBody PastCategoryRuleService.Apply input) {
        return pastCategories.apply(Api.user(principal), Kind.EXPENSE, input);
    }

    @GetMapping("/past-income")
    PastCategoryRuleService.Preview previewPastIncome(Principal principal,
            @RequestParam(defaultValue = "false") boolean includeCategorized) {
        return pastCategories.preview(Api.user(principal), Kind.INCOME, includeCategorized);
    }

    @PostMapping("/past-income")
    PastCategoryRuleService.Result applyPastIncome(Principal principal, @Valid @RequestBody PastCategoryRuleService.Apply input) {
        return pastCategories.apply(Api.user(principal), Kind.INCOME, input);
    }

    record Added(int rulesAdded) {}
}
