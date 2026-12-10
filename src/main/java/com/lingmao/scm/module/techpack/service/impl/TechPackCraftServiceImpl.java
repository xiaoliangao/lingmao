package com.lingmao.scm.module.techpack.service.impl;

import com.lingmao.scm.common.excel.Excel;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.page.Keywords;
import com.lingmao.scm.module.basic.dto.TreeNode;
import com.lingmao.scm.module.basic.service.CategoryService;
import com.lingmao.scm.module.style.dto.StyleRef;
import com.lingmao.scm.module.style.service.StyleService;
import com.lingmao.scm.module.system.service.UserService;
import com.lingmao.scm.module.techpack.dto.CraftContentVO;
import com.lingmao.scm.module.techpack.dto.CraftImportVO;
import com.lingmao.scm.module.techpack.dto.PackFileVO;
import com.lingmao.scm.module.techpack.dto.PackOwner;
import com.lingmao.scm.module.techpack.dto.SizeChartRowVO;
import com.lingmao.scm.module.techpack.dto.SizePartOption;
import com.lingmao.scm.module.techpack.dto.SizePartSuggest;
import com.lingmao.scm.module.techpack.entity.TechPack;
import com.lingmao.scm.module.techpack.mapper.SizeChartRowMapper;
import com.lingmao.scm.module.techpack.mapper.TechPackMapper;
import com.lingmao.scm.module.techpack.service.TechPackCraftService;
import com.lingmao.scm.module.techpack.service.TechPackService;
import com.lingmao.scm.module.techpack.service.impl.PackOwners.Ctx;
import com.lingmao.scm.security.LineScope;
import lombok.RequiredArgsConstructor;
import org.apache.poi.ss.usermodel.Workbook;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class TechPackCraftServiceImpl implements TechPackCraftService {

    private static final String NOT_FOUND = "这一版资料包不存在，可能已经被删除了";

    private final TechPackMapper techPackMapper;
    private final SizeChartRowMapper rowMapper;
    private final PackOwners packOwners;
    private final CraftContents craftContents;
    private final CraftImporter craftImporter;
    private final CraftExporter craftExporter;
    private final TechPackFiles techPackFiles;
    private final TechPackService techPackService;
    private final StyleService styleService;
    private final CategoryService categoryService;
    private final UserService userService;

    @Override
    public CraftImportVO craftImport(long id, InputStream file, String fileName, Integer table) {
        TechPack pack = getEntity(id);
        TechPackServiceImpl.FLOW.next("edit", pack.getStatus());
        PackOwner owner = packOwners.of(pack);
        if (owner.locked()) {
            throw new BizException(owner.lockedReason());
        }
        Ctx ctx = packOwners.context(owner);
        try (Workbook workbook = Excel.openAny(file)) {
            return craftImporter.parse(workbook, fileName, table,
                    new CraftImporter.Target(owner.code(), owner.sizeGroupId(), ctx.sizes()), craftContents.standard());
        } catch (IOException e) {
            throw new UncheckedIOException("读工艺单失败", e);
        }
    }

    @Override
    public Download craftExcel(long id) {
        TechPack pack = getEntity(id);
        CraftDoc doc = doc(pack);
        return new Download(doc.fileName("xlsx"), craftExporter.excel(doc));
    }

    @Override
    public Download craftPdf(long id, boolean withBom) {
        TechPack pack = getEntity(id);
        CraftDoc doc = doc(pack);
        List<PackFileVO> images = techPackFiles.list(id).stream().filter(f -> TechPackFiles.CRAFT_IMAGE.equals(f.category())).toList();
        return new Download(doc.fileName("pdf"), craftExporter.pdf(doc, images,
                withBom ? techPackService.detail(id).getBomItems() : null));
    }

    private CraftDoc doc(TechPack pack) {
        Ctx ctx = packOwners.context(pack);
        CraftContentVO craft = craftContents.view(pack, ctx.sizes());
        String author = pack.getCreateBy() == null ? null : userService.nicknames(Set.of(pack.getCreateBy())).get(pack.getCreateBy());
        return craftExporter.doc(pack, ctx, craft, author);
    }

    @Override
    public List<SizePartOption> sizeParts(String keyword) {
        return rowMapper.selectParts(Keywords.contains(keyword, 32));
    }

    @Override
    public SizePartSuggest sizePartsSuggest(long id) {
        TechPack pack = getEntity(id);
        Long categoryId = rowMapper.selectStyleCategory(pack.getStyleId());
        if (categoryId == null) {
            return null;
        }
        Map<Long, TreeNode> nodes = new HashMap<>();
        index(categoryService.tree(), nodes);
        LineScope lines = LineScope.current();
        // 本品类没有就往上一级找，一直到顶；每一级找它和它下面所有品类里的款
        for (TreeNode at = nodes.get(categoryId); at != null; at = at.getParentId() == null ? null : nodes.get(at.getParentId())) {
            List<Long> ids = new ArrayList<>();
            descendants(at, ids);
            Long found = rowMapper.selectLatestPackWithRows(pack.getStyleId(), ids, lines);
            if (found != null) {
                TechPack source = techPackMapper.selectById(found);
                StyleRef style = styleService.refs(List.of(source.getStyleId())).get(source.getStyleId());
                SizePartSuggest vo = new SizePartSuggest();
                vo.setStyleId(source.getStyleId());
                vo.setStyleCode(style == null ? null : style.code());
                vo.setCategoryName(at.getName());
                List<SizeChartRowVO> rows = craftContents.rows(found, List.of());
                rows.forEach(r -> {
                    r.getValues().clear();
                    r.getSplits().clear();
                });
                vo.setRows(rows);
                return vo;
            }
        }
        return null;
    }

    private static void index(List<TreeNode> nodes, Map<Long, TreeNode> out) {
        for (TreeNode n : nodes) {
            out.put(n.getId(), n);
            index(n.getChildren(), out);
        }
    }

    private static void descendants(TreeNode node, List<Long> out) {
        out.add(node.getId());
        node.getChildren().forEach(c -> descendants(c, out));
    }

    /** 不存在、款式不在我的品类线里都是 404（同 TechPackServiceImpl） */
    private TechPack getEntity(long id) {
        TechPack pack = techPackMapper.selectById(id);
        if (pack == null || !styleService.visible(pack.getStyleId())) {
            throw new BizException(404, NOT_FOUND);
        }
        return pack;
    }
}
