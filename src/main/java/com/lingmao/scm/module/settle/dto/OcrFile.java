package com.lingmao.scm.module.settle.dto;

/**
 * 交给识别的一个原件（照片、PDF）。存库时 url 是不带签名的 /files/...，返回给页面时带签名
 *
 * @param url  文件地址
 * @param name 原文件名
 * @param size 字节数
 */
public record OcrFile(String url, String name, Long size) {
}
