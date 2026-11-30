package com.lingmao.scm.module.contract.dto;

/**
 * 导入、更新模板的结果。
 *
 * @param id        模板 id
 * @param versionNo 这次出的版本号
 */
public record TemplateUploadVO(Long id, Integer versionNo) {
}
