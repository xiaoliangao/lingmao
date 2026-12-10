package com.lingmao.scm.common.excel;

import java.util.List;

/**
 * 预览走到检查的终点（ExcelImport.dataOrThrow、ExcelBook.throwIfInvalid）就停：带着到这一步查出来的全部问题，
 * 由 ImportSource.runPreview 接住。不是 BizException：导入代码里接 BizException 的地方（单格、单行的检查）接不住它，
 * 后面的写库准备（存图片、发流水号……）一步都不会走到
 */
final class ImportPreviewStop extends RuntimeException {

    private final transient List<ImportError> errors;

    ImportPreviewStop(List<ImportError> errors) {
        super("import preview checkpoint", null, false, false);
        this.errors = List.copyOf(errors);
    }

    List<ImportError> errors() {
        return errors;
    }
}
