-- 清理上传目录时按原件地址查识别任务，失败、已核对的任务也保留原件。
CREATE INDEX idx_stl_ocr_task_files ON stl_ocr_task USING gin (files jsonb_path_ops);
CREATE INDEX idx_tp_ocr_task_files ON tp_ocr_task USING gin (files jsonb_path_ops);
