package spring.ai.example.spring_ai_demo.rag.model;

import java.util.List;

public record CleanedContent(SourceFormat format, List<RagBlock> blocks, String plainText) {

    public CleanedContent {
        blocks = List.copyOf(blocks);
    }
}
