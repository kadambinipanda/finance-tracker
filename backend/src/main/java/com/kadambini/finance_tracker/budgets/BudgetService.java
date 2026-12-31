package com.kadambini.finance_tracker.budgets;

import com.kadambini.finance_tracker.categories.CategoryService;
import com.kadambini.finance_tracker.common.Api;
import com.kadambini.finance_tracker.common.Money;
import com.kadambini.finance_tracker.transactions.LedgerService;
import jakarta.validation.constraints.NotNull;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.stream.Collectors;

@Service
public class BudgetService {
    public record Input(@NotNull Long categoryId, @NotNull YearMonth month, @NotNull BigDecimal limitAmount) {}
    public record Budget(long id, long categoryId, LocalDate period, BigDecimal limitAmount) {}
    public record Status(long id, long categoryId, String category, BigDecimal limitAmount, BigDecimal spent,
                         BigDecimal remaining, BudgetStatus status) {}

    private final JdbcClient db;
    private final CategoryService categories;
    private final LedgerService ledger;

    BudgetService(JdbcClient db, CategoryService categories, LedgerService ledger) {
        this.db = db;
        this.categories = categories;
        this.ledger = ledger;
    }

    Api.Page<Budget> list(long user, YearMonth month, int page, int size) {
        int offset = Api.Page.offset(page, size);
        var items = db.sql("""
                SELECT id, category_id, period, limit_amount FROM budgets
                WHERE user_id = :user AND period = :period ORDER BY id LIMIT :size OFFSET :offset
                """).param("user", user).param("period", month.atDay(1)).param("size", size)
                .param("offset", offset).query(Budget.class).list();
        long total = db.sql("SELECT COUNT(*) FROM budgets WHERE user_id = :user AND period = :period")
                .param("user", user).param("period", month.atDay(1)).query(Long.class).single();
        return new Api.Page<>(items, page, size, total);
    }

    Budget create(long user, Input input) {
        return write(user, input, db.sql("""
                INSERT INTO budgets (user_id, category_id, period, limit_amount)
                VALUES (:user, :category, :period, :limit) RETURNING id, category_id, period, limit_amount
                """));
    }

    Budget update(long user, long id, Input input) {
        return write(user, input, db.sql("""
                UPDATE budgets SET category_id = :category, period = :period, limit_amount = :limit
                WHERE user_id = :user AND id = :id RETURNING id, category_id, period, limit_amount
                """).param("id", id));
    }

    private Budget write(long user, Input input, JdbcClient.StatementSpec query) {
        if (categories.require(user, input.categoryId()).type() != CategoryService.Kind.EXPENSE) {
            throw Api.invalid("Budgets require an expense category.");
        }
        try {
            return query.param("user", user).param("category", input.categoryId()).param("period", input.month().atDay(1))
                    .param("limit", Money.positive(input.limitAmount())).query(Budget.class).optional()
                    .orElseThrow(() -> Api.missing("Budget"));
        } catch (DuplicateKeyException exception) {
            throw Api.conflict("This category already has a budget for the selected month.");
        }
    }

    void delete(long user, long id) {
        if (db.sql("DELETE FROM budgets WHERE user_id = :user AND id = :id")
                .param("user", user).param("id", id).update() == 0) {
            throw Api.missing("Budget");
        }
    }

    public List<Status> status(long user, YearMonth month) {
        return status(user, month, ledger.expenses(user, month.atDay(1), month.plusMonths(1).atDay(1)));
    }

    public List<Status> status(long user, YearMonth month, List<LedgerService.CategoryAmount> spending) {
        var budgets = db.sql("""
                SELECT id, category_id, period, limit_amount FROM budgets
                WHERE user_id = :user AND period = :period ORDER BY id
                """).param("user", user).param("period", month.atDay(1)).query(Budget.class).list();
        var names = categories.byIds(user, budgets.stream().map(Budget::categoryId).toList());
        var amounts = spending.stream().collect(Collectors.toMap(LedgerService.CategoryAmount::categoryId,
                LedgerService.CategoryAmount::amount));
        return budgets.stream().map(budget -> {
            var spent = amounts.getOrDefault(budget.categoryId(), Money.ZERO);
            return new Status(budget.id(), budget.categoryId(), names.get(budget.categoryId()).name(),
                    budget.limitAmount(), spent, budget.limitAmount().subtract(spent),
                    BudgetStatus.forSpend(spent, budget.limitAmount()));
        }).toList();
    }
}
