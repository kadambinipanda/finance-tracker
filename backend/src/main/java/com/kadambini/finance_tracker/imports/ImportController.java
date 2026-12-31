package com.kadambini.finance_tracker.imports;

import com.kadambini.finance_tracker.common.Api;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/v1/imports")
class ImportController {
    private final ImportService imports;

    ImportController(ImportService imports) {
        this.imports = imports;
    }

    @PostMapping("/mapping")
    ImportService.Mapping mapping(@Valid @RequestBody ImportService.Upload upload) {
        return imports.mapping(upload);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    ImportService.Preview preview(Principal principal, @Valid @RequestBody ImportService.Input input) {
        return imports.preview(Api.user(principal), input);
    }

    @PostMapping(path = "/statement/read", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    List<StatementPdfReader.Line> readStatement(@RequestParam MultipartFile file,
                                                 @RequestParam(required = false) String password) {
        if (file.isEmpty() || file.getSize() > 10_000_000) {
            throw Api.invalid("Choose a PDF statement under 10 MB.");
        }
        try {
            return StatementPdfReader.read(file.getBytes(), password);
        } catch (IOException exception) {
            throw Api.invalid("The statement upload could not be read.");
        }
    }

    @PostMapping(path = "/statement/spreadsheet", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    StatementSpreadsheet.Sheet readSpreadsheet(@RequestParam MultipartFile file,
                                                @RequestParam(required = false) String password,
                                                @RequestParam(defaultValue = "0") int sheet) {
        if (file.isEmpty() || file.getSize() > 10_000_000) {
            throw Api.invalid("Choose an Excel statement under 10 MB.");
        }
        try (var stream = file.getInputStream()) {
            return StatementSpreadsheet.read(stream, password, sheet);
        } catch (IOException exception) {
            throw Api.invalid("The spreadsheet upload could not be read.");
        }
    }

    @PostMapping("/statement/map")
    List<StatementPdfReader.Line> mapSpreadsheet(@Valid @RequestBody StatementSpreadsheet.Mapping input) {
        return StatementSpreadsheet.map(input);
    }

    @PostMapping("/statement/preview")
    @ResponseStatus(HttpStatus.CREATED)
    ImportService.Preview previewStatement(Principal principal, @Valid @RequestBody ImportService.StatementInput input) {
        return imports.previewStatement(Api.user(principal), input);
    }

    @PostMapping("/{id}/commit")
    ImportService.Batch commit(Principal principal, @PathVariable long id) {
        return imports.commit(Api.user(principal), id);
    }

    @PostMapping("/{id}/undo")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void undo(Principal principal, @PathVariable long id) { imports.undo(Api.user(principal), id); }

    @GetMapping("/history")
    Api.Page<ImportService.History> history(Principal principal, @RequestParam(defaultValue = "0") int page,
                                          @RequestParam(defaultValue = "25") int size) {
        return imports.history(Api.user(principal), page, size);
    }
}
