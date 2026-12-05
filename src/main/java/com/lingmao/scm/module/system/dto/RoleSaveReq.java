package com.lingmao.scm.module.system.dto;

import com.lingmao.scm.module.system.entity.RoleDataScope;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 新增 / 修改角色的入参 */
@Data
public class RoleSaveReq {

    @NotBlank(message = "编码不能为空")
    @Size(max = 64, message = "编码最长 64")
    @Pattern(regexp = "^[a-z][a-z0-9_]*$", message = "编码只能是小写字母、数字、下划线，且以字母开头")
    private String code;

    @NotBlank(message = "名称不能为空")
    @Size(max = 64, message = "名称最长 64")
    private String name;

    /** 不传用默认值；保存是整体覆盖，显式传 null 等于清空，这一列不能空，所以拦住（下同） */
    @NotNull(message = "排序不能为空")
    private Integer sort = 0;

    @NotNull(message = "状态不能为空")
    @Min(value = 0, message = "状态只能是 0 或 1")
    @Max(value = 1, message = "状态只能是 0 或 1")
    private Integer status = 1;

    @Size(max = 255, message = "备注最长 255")
    private String remark;

    /** ALL 全部 / SELF 本人；不传是本人：忘了设最多是看不到别人的单，不会看到不该看的（RFC 001 §8）。别的值在读请求体时就是 400 */
    @NotNull(message = "数据范围不能为空")
    private RoleDataScope dataScope = RoleDataScope.SELF;

    /**
     * 审核不受数据范围限制（PRD §3.2，用户 11-21 定）：本人范围的角色勾上后，有审核权限的变更单、出入库单、盘点单待审时
     * 也看得到、审得了。不传是 false；数据范围是全部的存 false（用不着）
     */
    @NotNull(message = "审核不受数据范围限制不能为空")
    private Boolean auditAnyScope = false;

    /** 全部业务权限（管理后台除外），不传为 false；原分配菜单仍保留，关闭后继续按分配菜单计算。 */
    @NotNull(message = "全部业务权限不能为空")
    private Boolean allBusiness = false;
}
