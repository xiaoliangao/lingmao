package com.lingmao.scm.module.basic.service.impl;

import com.lingmao.scm.common.excel.ImportPreview;
import com.lingmao.scm.common.excel.ImportSource;
import com.lingmao.scm.common.excel.ImportResult;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.mybatis.Updates;
import com.lingmao.scm.module.basic.dto.MaterialCategorySaveReq;
import com.lingmao.scm.module.basic.dto.TreeNode;
import com.lingmao.scm.module.basic.entity.MaterialCategory;
import com.lingmao.scm.module.basic.mapper.MaterialCategoryMapper;
import com.lingmao.scm.module.basic.service.MaterialCategoryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Collection;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class MaterialCategoryServiceImpl implements MaterialCategoryService {

    private final MaterialCategoryMapper materialCategoryMapper;
    private final CategoryTreeImport treeImport;

    @Override
    public List<TreeNode> tree() {
        return TreeNode.build(materialCategoryMapper.selectList(null).stream().map(MaterialCategoryServiceImpl::node).toList());
    }

    @Override
    public List<TreeNode> enabledTree() {
        return TreeNode.build(materialCategoryMapper.selectList(new LambdaQueryWrapper<MaterialCategory>()
                        .eq(MaterialCategory::getStatus, Statuses.ENABLED))
                .stream().map(MaterialCategoryServiceImpl::node).toList());
    }

    @Override
    public MaterialCategory getById(long id) {
        MaterialCategory category = materialCategoryMapper.selectById(id);
        if (category == null) {
            throw new BizException(404, "物料分类不存在: " + id);
        }
        return category;
    }

    @Override
    public void requireExists(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) return;
        if (ids.stream().anyMatch(Objects::isNull)) throw new BizException(400, "物料分类不能为空");
        List<Long> wanted = ids.stream().distinct().toList();
        Set<Long> found = materialCategoryMapper.selectList(new LambdaQueryWrapper<MaterialCategory>()
                        .select(MaterialCategory::getId).in(MaterialCategory::getId, wanted)).stream()
                .map(MaterialCategory::getId).collect(Collectors.toSet());
        for (Long id : wanted) {
            if (!found.contains(id)) throw new BizException(404, "物料分类不存在: " + id);
        }
    }

    @Override
    @Transactional
    public Long create(MaterialCategorySaveReq req) {
        MaterialCategory category = new MaterialCategory();
        String name = Texts.trim(req.getName());
        String code = Texts.upper(req.getCode());
        if (req.getParentId() == null) {
            category.setLevel(1);   // 一级的编码选填：编码规则里用了"一级分类编码"才要
        } else {
            MaterialCategory parent = materialCategoryMapper.selectById(req.getParentId());
            if (parent == null) {
                throw new BizException("上级分类不存在，可能刚被删了，请刷新");
            }
            if (parent.getLevel() != 1) {
                throw new BizException("物料分类只有两级，二级下面不能再加");
            }
            if (code == null) {
                throw new BizException(400, "二级分类要填 2 位编码（字母或数字）：物料编码里要用");
            }
            category.setParentId(parent.getId());
            category.setLevel(2);
        }
        ensureCodeUnique(category.getParentId(), code, null);
        category.setCode(code);
        ensureNameUnique(category.getParentId(), name, null);
        category.setName(name);
        category.setSort(req.getSort());
        materialCategoryMapper.insert(category);
        return category.getId();
    }

    @Override
    @Transactional
    public void update(long id, MaterialCategorySaveReq req) {
        MaterialCategory category = getById(id);
        if (!Objects.equals(category.getParentId(), req.getParentId())) {
            throw new BizException("上级建好就不能改：要挪到别的上级下面，在那里新建一个，再把这个停用或删掉");
        }
        // 编码能改（RFC 018 §8.3）：物料编码的格式由编码规则定，改了只影响以后新编的，已有的物料编码不变
        String code = Texts.upper(req.getCode());
        if (category.getLevel() == 2 && code == null) {
            throw new BizException(400, "二级分类要填 2 位编码（字母或数字）：物料编码里要用");
        }
        ensureCodeUnique(category.getParentId(), code, id);
        category.setCode(code);
        String name = Texts.trim(req.getName());
        ensureNameUnique(category.getParentId(), name, id);
        category.setName(name);
        category.setSort(req.getSort());
        materialCategoryMapper.update(category, Updates.replaceById(category));
    }

    @Override
    @Transactional
    public void delete(long id) {
        getById(id);
        long children = materialCategoryMapper.selectCount(new LambdaQueryWrapper<MaterialCategory>()
                .eq(MaterialCategory::getParentId, id));
        if (children > 0) {
            throw new BizException("下面还有 " + children + " 个二级分类，先删掉它们");
        }
        materialCategoryMapper.deleteById(id);   // 下面有物料，外键拦住 → 1005
    }

    @Override
    @Transactional
    public void enable(long id) {
        Statuses.set(materialCategoryMapper, MaterialCategory::new, id, Statuses.ENABLED, "物料分类");
    }

    @Override
    @Transactional
    public void disable(long id) {
        Statuses.set(materialCategoryMapper, MaterialCategory::new, id, Statuses.DISABLED, "物料分类");
    }

    /** 同一个上级下编码不重复（一级之间也不重复）；不同一级下面的二级可以都叫 03 */
    private void ensureCodeUnique(Long parentId, String code, Long excludeId) {
        if (code == null) {
            return;
        }
        LambdaQueryWrapper<MaterialCategory> q = new LambdaQueryWrapper<MaterialCategory>().eq(MaterialCategory::getCode, code)
                .ne(excludeId != null, MaterialCategory::getId, excludeId);
        q = parentId == null ? q.isNull(MaterialCategory::getParentId) : q.eq(MaterialCategory::getParentId, parentId);
        if (materialCategoryMapper.exists(q)) {
            throw new BizException("分类编码 " + code + (parentId == null ? " 已经有一级分类用了" : " 在这个上级下已经有了"));
        }
    }

    private void ensureNameUnique(Long parentId, String name, Long excludeId) {
        boolean taken = materialCategoryMapper.exists(new LambdaQueryWrapper<MaterialCategory>()
                .eq(parentId != null, MaterialCategory::getParentId, parentId)
                .isNull(parentId == null, MaterialCategory::getParentId)
                .eq(MaterialCategory::getName, name)
                .ne(excludeId != null, MaterialCategory::getId, excludeId));
        if (taken) {
            throw new BizException("同一个上级下已经有「" + name + "」了");
        }
    }

    private static TreeNode node(MaterialCategory c) {
        return new TreeNode(c.getId(), c.getParentId(), c.getCode(), c.getName(), c.getLevel(), c.getSort(), c.getStatus());
    }

    @Override
    public byte[] importTemplate() {
        return treeImport.template(CategoryTreeImport.Kind.MATERIAL);
    }

    @Override
    public ImportResult importExcel(ImportSource source) {
        return treeImport.importExcel(CategoryTreeImport.Kind.MATERIAL, source);
    }

    @Override
    public ImportPreview importPreview(ImportSource source) {
        return treeImport.preview(CategoryTreeImport.Kind.MATERIAL, source);
    }
}
