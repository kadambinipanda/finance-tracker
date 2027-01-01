package com.kadambini.finance_tracker.portfolio;

import com.kadambini.finance_tracker.common.Api;
import com.kadambini.finance_tracker.imports.ZerodhaEvidence;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.security.Principal;

@RestController
@RequestMapping("/api/v1/portfolio/reconciliation")
class PortfolioReconciliationController {
    private final PortfolioReconciliation reconciliation;

    PortfolioReconciliationController(PortfolioReconciliation reconciliation) {
        this.reconciliation = reconciliation;
    }

    @PostMapping(path = "/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    PortfolioReconciliation.Preview preview(Principal principal, @RequestParam MultipartFile file,
                                             @RequestParam(required = false) String password) {
        return reconciliation.preview(Api.user(principal), read(file, password));
    }

    @PostMapping(path = "/apply", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    PortfolioReconciliation.Applied apply(Principal principal, @RequestParam MultipartFile file,
                                           @RequestParam(required = false) String password, @RequestParam String revision) {
        if (!revision.matches("[0-9a-f]{64}")) throw Api.invalid("Review the workbook before applying changes.");
        return reconciliation.apply(Api.user(principal), read(file, password), revision);
    }

    private ZerodhaEvidence.Report read(MultipartFile file, String password) {
        if (file.isEmpty() || file.getSize() > 10_000_000) throw Api.invalid("Choose a Zerodha workbook under 10 MB.");
        try (var input = file.getInputStream()) {
            return ZerodhaEvidence.read(input, password);
        } catch (IOException exception) {
            throw Api.invalid("The workbook could not be read.");
        }
    }
}
