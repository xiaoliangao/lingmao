package com.lingmao.scm.module.system.service;

/** 写第一个字节之前就有持久的登记，上传中断也找得到。 */
public interface UploadCatalog {
    void begin(UploadStore.Slot slot);
    void ready(UploadStore.Slot slot, UploadStore.Stored stored);
    void failed(UploadStore.Slot slot);

    /** 锁住已登记的原件再保存引用，和孤儿清理互斥。 */
    void saveWithReferences(java.util.List<String> urls, Runnable save);
}
