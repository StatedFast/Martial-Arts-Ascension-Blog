package spring.ai.example.spring_ai_demo.rag.chunk;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import spring.ai.example.spring_ai_demo.rag.config.RagChunkingProperties;
import spring.ai.example.spring_ai_demo.rag.model.RagBlock;
import spring.ai.example.spring_ai_demo.rag.model.RagBlockType;
import spring.ai.example.spring_ai_demo.rag.model.RagChunk;
import spring.ai.example.spring_ai_demo.rag.model.RagDocument;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * 把 rag_document.blocks 合并成可检索的 chunk。
 *
 * <p>规则：
 * <ul>
 *   <li>只在同一 headingPath 内合并，不把两个章节拼进一个 chunk；</li>
 *   <li>普通文本优先在句号/问号/分号/换行处断开，代码和表格优先按行断开；</li>
 *   <li>达到 targetSize 后在下一个语义单元前切块，单块不超过 maxSize；</li>
 *   <li>相邻块保留最多 overlap 个字符的尾巴，避免答案刚好落在切点两侧。</li>
 * </ul>
 * 不调用任何模型，因而纯函数、可单测、可重复运行。
 */
@Component
@RequiredArgsConstructor
public class RagChunker {

    private final RagChunkingProperties properties;

    public List<RagChunk> chunk(RagDocument document) {
        Objects.requireNonNull(document, "document");
        int maxSize = Math.max(100, properties.getMaxSize());
        int targetSize = Math.min(maxSize, Math.max(50, properties.getTargetSize()));
        int overlap = Math.min(Math.max(0, properties.getOverlap()), Math.max(0, maxSize - 100));

        List<DraftChunk> drafts = new ArrayList<>();
        if (document.getBlocks() != null && !document.getBlocks().isEmpty()) {
            List<RagBlock> group = new ArrayList<>();
            List<String> groupPath = null;
            for (RagBlock block : document.getBlocks()) {
                if (block == null || block.type() == RagBlockType.HEADING || block.text() == null
                        || block.text().isBlank()) {
                    continue;
                }
                List<String> path = block.headingPath() == null ? List.of() : List.copyOf(block.headingPath());
                if (groupPath != null && !groupPath.equals(path)) {
                    packGroup(group, groupPath, maxSize, targetSize, overlap, drafts);
                    group.clear();
                }
                groupPath = path;
                group.add(block);
            }
            if (!group.isEmpty()) {
                packGroup(group, groupPath == null ? List.of() : groupPath, maxSize, targetSize, overlap, drafts);
            }
        }

        // 极少数文档可能只有标题或没有 blocks；plain_text 仍可兜底成一个章节。
        if (drafts.isEmpty() && document.getPlainText() != null && !document.getPlainText().isBlank()) {
            List<Unit> units = splitText(document.getPlainText(), RagBlockType.PARAGRAPH, 0, maxSize);
            packUnits(units, List.of(), targetSize, maxSize, overlap, drafts);
        }

        String title = Objects.requireNonNullElse(document.getTitle(), "");
        List<RagChunk> chunks = new ArrayList<>(drafts.size());
        for (int i = 0; i < drafts.size(); i++) {
            DraftChunk draft = drafts.get(i);
            String text = draft.text();
            chunks.add(new RagChunk(i, title, draft.headingPath(), text, text.length(),
                    hash(title, draft.headingPath(), text)));
        }
        return List.copyOf(chunks);
    }

    private void packGroup(List<RagBlock> blocks, List<String> headingPath, int maxSize, int targetSize,
                           int overlap, List<DraftChunk> drafts) {
        List<Unit> units = new ArrayList<>();
        int ordinal = 0;
        for (RagBlock block : blocks) {
            units.addAll(splitBlock(block, ordinal++, maxSize));
        }
        packUnits(units, headingPath, targetSize, maxSize, overlap, drafts);
    }

    private List<Unit> splitBlock(RagBlock block, int ordinal, int maxSize) {
        List<Unit> units = new ArrayList<>();
        if (block.type() == RagBlockType.CODE || block.type() == RagBlockType.TABLE) {
            String normalized = block.text().replace("\r\n", "\n").replace('\r', '\n');
            for (String line : normalized.split("\n", -1)) {
                if (line.isBlank()) {
                    continue;
                }
                addOversize(line.stripTrailing(), block.type(), ordinal, maxSize, units);
            }
            return units;
        }
        units.addAll(splitText(block.text(), block.type(), ordinal, maxSize));
        return units;
    }

    /**
     * 在句子边界切分普通文本；单个句子仍超过 maxSize 时再按空白/标点/硬上限切。
     */
    private List<Unit> splitText(String raw, RagBlockType type, int ordinal, int maxSize) {
        List<Unit> units = new ArrayList<>();
        String text = raw.replace("\r\n", "\n").replace('\r', '\n').strip();
        if (text.isEmpty()) {
            return units;
        }
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean boundary = c == '\n' || c == '。' || c == '！' || c == '？' || c == '；'
                    || ((c == '!' || c == '?' || c == ';' || c == '.')
                    && (i + 1 == text.length() || Character.isWhitespace(text.charAt(i + 1))));
            if (boundary) {
                addOversize(text.substring(start, i + 1).strip(), type, ordinal, maxSize, units);
                start = i + 1;
            }
        }
        if (start < text.length()) {
            addOversize(text.substring(start).strip(), type, ordinal, maxSize, units);
        }
        return units;
    }

    private void addOversize(String piece, RagBlockType type, int ordinal, int maxSize, List<Unit> units) {
        String remaining = piece == null ? "" : piece.strip();
        while (remaining.length() > maxSize) {
            int cut = findCut(remaining, maxSize);
            String head = remaining.substring(0, cut).strip();
            if (!head.isEmpty()) {
                units.add(new Unit(head, type, ordinal));
            }
            remaining = remaining.substring(cut).stripLeading();
        }
        if (!remaining.isEmpty()) {
            units.add(new Unit(remaining, type, ordinal));
        }
    }

    private int findCut(String text, int maxSize) {
        int lower = Math.max(1, maxSize / 2);
        for (int i = maxSize; i > lower; i--) {
            char c = text.charAt(i - 1);
            if (Character.isWhitespace(c) || isPreferredCutPunctuation(c)) {
                return i;
            }
        }
        int cut = maxSize;
        // 不把 UTF-16 代理对从中间切开。
        if (cut > 1 && Character.isHighSurrogate(text.charAt(cut - 1))
                && Character.isLowSurrogate(text.charAt(cut))) {
            cut--;
        }
        return Math.max(1, cut);
    }

    private boolean isPreferredCutPunctuation(char c) {
        return "，。！？；：、,.!?;:)]}）】》」』".indexOf(c) >= 0;
    }

    private void packUnits(List<Unit> units, List<String> headingPath, int targetSize, int maxSize,
                           int overlapSize, List<DraftChunk> drafts) {
        StringBuilder current = new StringBuilder();
        Unit previous = null;
        for (Unit unit : units) {
            if (unit.text().isBlank()) {
                continue;
            }
            String separator = previous == null ? "" : separator(previous, unit);
            boolean mustFlush = current.length() > 0
                    && (current.length() >= targetSize
                    || current.length() + separator.length() + unit.text().length() > maxSize);
            if (mustFlush) {
                String finished = current.toString().strip();
                if (!finished.isEmpty()) {
                    drafts.add(new DraftChunk(headingPath, finished));
                }
                String overlap = overlapTail(finished, overlapSize);
                current.setLength(0);
                if (overlap.isEmpty()) {
                    previous = null;
                } else {
                    current.append(overlap);
                    previous = new Unit(overlap, previous.type(), previous.ordinal());
                }
                separator = previous == null ? "" : separator(previous, unit);
                if (current.length() > 0
                        && current.length() + separator.length() + unit.text().length() > maxSize) {
                    // 当前 unit 本身已经很长时，宁可不带重叠，也不能超过硬上限。
                    current.setLength(0);
                    previous = null;
                    separator = "";
                }
            }
            if (current.length() > 0) {
                current.append(separator);
            }
            current.append(unit.text());
            previous = unit;
        }
        if (!current.isEmpty()) {
            String last = current.toString().strip();
            if (!last.isEmpty()) {
                drafts.add(new DraftChunk(headingPath, last));
            }
        }
    }

    private String separator(Unit previous, Unit current) {
        if (previous.ordinal() != current.ordinal()) {
            return "\n\n";
        }
        return "\n";
    }

    /**
     * 从块尾取最多 overlapSize 个字符；尽量从句号/换行之后开始，避免重叠区从半句话开始。
     */
    private String overlapTail(String text, int overlapSize) {
        if (overlapSize <= 0 || text.length() <= overlapSize) {
            return "";
        }
        String tail = text.substring(text.length() - overlapSize).strip();
        int minUseful = Math.max(8, overlapSize / 3);
        for (int i = 0; i < tail.length() - 1; i++) {
            char c = tail.charAt(i);
            if (c == '\n' || c == '。' || c == '！' || c == '？' || c == '；'
                    || ((c == '.' || c == '!' || c == '?' || c == ';')
                    && Character.isWhitespace(tail.charAt(i + 1)))) {
                String candidate = tail.substring(i + 1).strip();
                if (candidate.length() >= minUseful) {
                    return candidate;
                }
            }
        }
        // 没有可用的句界时，尽量从空白后开始，至少不把一个英文单词拆在两块里。
        int whitespace = tail.indexOf(' ');
        if (whitespace >= 0 && whitespace < tail.length() - 1) {
            String candidate = tail.substring(whitespace + 1).strip();
            if (candidate.length() >= minUseful) {
                return candidate;
            }
        }
        return tail;
    }

    private String hash(String title, List<String> headingPath, String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String payload = title + "\n" + String.join(" / ", headingPath) + "\n" + text;
            return HexFormat.of().formatHex(digest.digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JDK 缺少 SHA-256", e);
        }
    }

    private record Unit(String text, RagBlockType type, int ordinal) {
    }

    private record DraftChunk(List<String> headingPath, String text) {
        private DraftChunk {
            headingPath = List.copyOf(headingPath);
        }
    }
}
