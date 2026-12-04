package com.lingmao.scm;

import com.lingmao.scm.module.biz.dto.AttachmentReq;
import com.lingmao.scm.module.style.dto.StyleColorInput;

import java.util.Arrays;
import java.util.List;

public final class TestStyleColors {
    private TestStyleColors() {}

    public static List<StyleColorInput> colors(Long... ids) {
        return Arrays.stream(ids).map(id -> {
            AttachmentReq image = new AttachmentReq();
            image.setUrl("/files/test/color-" + id + ".jpg");
            image.setName("颜色.jpg");
            return new StyleColorInput(id, image);
        }).toList();
    }
}
