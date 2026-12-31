package com.kadambini.finance_tracker.accounts;

import com.kadambini.finance_tracker.common.Api;
import com.kadambini.finance_tracker.common.Money;
import com.kadambini.finance_tracker.transactions.LedgerService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/v1/accounts")
class AccountController {
    private final AccountService accounts;
    private final LedgerService ledger;

    AccountController(AccountService accounts, LedgerService ledger) {
        this.accounts = accounts;
        this.ledger = ledger;
    }

    record Item(long id, String name, AccountService.Type type, BigDecimal openingBalance,
                String currency, BigDecimal currentBalance, List<String> upiIds, List<String> accountNumbers) {
        Item(AccountService.Account account, BigDecimal delta) {
            this(account.id(), account.name(), account.type(), account.openingBalance(), account.currency(),
                    account.openingBalance().add(delta), account.upiIds(), account.accountNumbers());
        }
    }

    @GetMapping
    Api.Page<Item> list(Principal principal, @RequestParam(defaultValue = "0") int page,
                        @RequestParam(defaultValue = "25") int size) {
        long user = Api.user(principal);
        var result = accounts.list(user, page, size);
        var deltas = ledger.deltas(user, result.items().stream().map(AccountService.Account::id).toList());
        return new Api.Page<>(result.items().stream()
                .map(account -> new Item(account, deltas.getOrDefault(account.id(), Money.ZERO))).toList(),
                page, size, result.total());
    }

    @GetMapping("/{id}")
    Item read(Principal principal, @PathVariable long id) {
        long user = Api.user(principal);
        return new Item(accounts.require(user, id),
                ledger.deltas(user, List.of(id)).getOrDefault(id, Money.ZERO));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Item create(Principal principal, @Valid @RequestBody AccountService.Input input) {
        return new Item(accounts.create(Api.user(principal), input), Money.ZERO);
    }

    @PutMapping("/{id}")
    Item update(Principal principal, @PathVariable long id, @Valid @RequestBody AccountService.Input input) {
        long user = Api.user(principal);
        var account = accounts.update(user, id, input);
        return new Item(account, ledger.deltas(user, List.of(id)).getOrDefault(id, Money.ZERO));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(Principal principal, @PathVariable long id) {
        accounts.delete(Api.user(principal), id);
    }
}
