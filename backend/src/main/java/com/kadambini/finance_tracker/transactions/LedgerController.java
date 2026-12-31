package com.kadambini.finance_tracker.transactions;

import com.kadambini.finance_tracker.common.Api;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/transactions")
class LedgerController {
    private final LedgerService ledger;
    private final TransferReclassificationService reclassification;

    LedgerController(LedgerService ledger, TransferReclassificationService reclassification) {
        this.ledger = ledger;
        this.reclassification = reclassification;
    }

    @GetMapping
    Api.Page<LedgerService.Entry> list(Principal principal, @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to, @RequestParam(required = false) Long accountId,
            @RequestParam(required = false) Long categoryId, @RequestParam(required = false) LedgerService.Type type,
            @RequestParam(required = false) String search, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        return ledger.list(Api.user(principal), from, to, accountId, categoryId, type, search, page, size);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    LedgerService.Entry add(Principal principal, @Valid @RequestBody LedgerService.Input input) {
        return ledger.add(Api.user(principal), input);
    }

    @GetMapping("/{id}")
    LedgerService.Entry read(Principal principal, @PathVariable long id) {
        return ledger.read(Api.user(principal), id);
    }

    @PutMapping("/{id}")
    LedgerService.Entry update(Principal principal, @PathVariable long id, @Valid @RequestBody LedgerService.Input input) {
        return ledger.update(Api.user(principal), id, input);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(Principal principal, @PathVariable long id) {
        ledger.delete(Api.user(principal), id);
    }

    @PostMapping("/transfers")
    @ResponseStatus(HttpStatus.CREATED)
    List<LedgerService.Entry> transfer(Principal principal, @Valid @RequestBody LedgerService.Transfer input) {
        return ledger.createTransfer(Api.user(principal), input);
    }

    @PostMapping("/self-transfers/preview")
    List<TransferReclassificationService.Row> previewSelfTransfers(Principal principal,
            @Valid @RequestBody TransferReclassificationService.Request input) {
        return reclassification.preview(Api.user(principal), input);
    }

    @PostMapping("/self-transfers")
    TransferReclassificationService.Result reclassify(Principal principal,
            @Valid @RequestBody TransferReclassificationService.Confirm input) {
        return reclassification.confirm(Api.user(principal), input);
    }

    @GetMapping("/transfers/{group}")
    List<LedgerService.Entry> readTransfer(Principal principal, @PathVariable UUID group) {
        return ledger.transfer(Api.user(principal), group);
    }
    @PutMapping("/transfers/{group}")
    List<LedgerService.Entry> updateTransfer(Principal principal, @PathVariable UUID group,
                                             @Valid @RequestBody LedgerService.Transfer input) {
        return ledger.updateTransfer(Api.user(principal), group, input);
    }
}
