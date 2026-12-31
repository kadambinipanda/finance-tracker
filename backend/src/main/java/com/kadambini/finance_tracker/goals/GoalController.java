package com.kadambini.finance_tracker.goals;

import com.kadambini.finance_tracker.common.Api;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.security.Principal;
import java.time.LocalDate;

@RestController
@RequestMapping("/api/v1/goals")
class GoalController {
    private final GoalService goals;

    GoalController(GoalService goals) {
        this.goals = goals;
    }

    @GetMapping
    Api.Page<GoalService.Item> list(Principal principal, @RequestParam(defaultValue = "0") int page,
                                                        @RequestParam(defaultValue = "25") int size) {
        return goals.list(Api.user(principal), page, size);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    GoalService.Item create(Principal principal, @Valid @RequestBody GoalService.Input input) {
        return goals.create(Api.user(principal), input);
    }

    @PutMapping("/{id}")
    GoalService.Item update(Principal principal, @PathVariable long id, @Valid @RequestBody GoalService.Input input) {
        return goals.update(Api.user(principal), id, input);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(Principal principal, @PathVariable long id) {
        goals.delete(Api.user(principal), id);
    }

    @GetMapping("/{id}/plan")
    GoalService.Plan plan(Principal principal, @PathVariable long id) {
        return goals.read(Api.user(principal), id).plan();
    }

    @PostMapping("/simulate")
    GoalService.Plan simulate(Principal principal, @Valid @RequestBody GoalService.Simulation input) {
        return goals.simulate(Api.user(principal), input);
    }

    @GetMapping("/savings-suggestion")
    GoalService.SavingsSuggestion suggestSavings(Principal principal, @RequestParam(required = false) LocalDate date,
                                                  @RequestParam(required = false) BigDecimal alreadySaved) {
        return goals.suggestSavings(Api.user(principal), date, alreadySaved);
    }
}
