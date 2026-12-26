package spring.ai.example.spring_ai_demo.rag.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import spring.ai.example.spring_ai_demo.rag.chunk.RagChunker;
import spring.ai.example.spring_ai_demo.rag.embedding.RagEmbeddingClient;
import spring.ai.example.spring_ai_demo.rag.model.RagChunk;
import spring.ai.example.spring_ai_demo.rag.model.RagDocument;
import spring.ai.example.spring_ai_demo.rag.repository.RagChunkRepository;
import spring.ai.example.spring_ai_demo.rag.repository.RagDocumentRepository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 把 rag_document 转成 rag_chunk + 向量。
 *
 * <p>重复执行是幂等的：同一文档、同一模型已有齐全向量时 ensureIndexed 直接跳过；
 * 文档正文变更后会整体替换该文档的全部 chunks 与 embeddings，不会留下旧片段参与检索。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RagIndexingService {

    private final RagDocumentRepository documentRepository;
    private final RagChunkRepository chunkRepository;
    private final RagChunker chunker;
    private final RagEmbeddingClient embeddingClient;

    /**
     * 仅在当前模型向量缺失时构建。供 FULL/INCREMENTAL 采集遇到“正文未变化的已有文档”时补齐第二步数据。
     */
    public boolean ensureIndexed(RagDocument document) {
        long documentId = requireDocumentId(document);
        if (chunkRepository.isDocumentIndexed(documentId, embeddingClient.modelId())) {
            return false;
        }
        replaceDocumentIndex(documentId, document);
        return true;
    }

    /**
     * 不带条件地重建单篇文档的分块与向量；新增/更新正文后调用。
     */
    public int indexDocument(RagDocument document) {
        long documentId = requireDocumentId(document);
        return replaceDocumentIndex(documentId, document);
    }

    /**
     * 强制重建全部文档；管理员改分块参数或想清掉旧模型向量后使用。
     */
    public IndexRebuildResult reindexAll() {
        List<RagDocument> documents = documentRepository.findAllDocuments();
        int indexedDocuments = 0;
        int failedDocuments = 0;
        long chunks = 0;
        List<String> errors = new ArrayList<>();
        for (RagDocument document : documents) {
            try {
                chunks += indexDocument(document);
                indexedDocuments++;
            } catch (Exception e) {
                failedDocuments++;
                if (errors.size() < 10) {
                    errors.add("articleId=" + document.getSourceId() + ": " + rootMessage(e));
                }
                log.warn("RAG reindex failed: articleId={}", document.getSourceId(), e);
            }
        }
        return new IndexRebuildResult(documents.size(), indexedDocuments, failedDocuments, chunks, errors);
    }

    private int replaceDocumentIndex(long documentId, RagDocument document) {
        List<RagChunk> chunks = chunker.chunk(document);
        List<float[]> vectors = List.of();
        if (!chunks.isEmpty()) {
            List<String> inputs = chunks.stream().map(RagChunk::embeddingText).toList();
            vectors = embeddingClient.embed(inputs);
            if (vectors == null || vectors.size() != chunks.size()) {
                throw new IllegalStateException("embedding 返回数量不一致: 期望 " + chunks.size()
                        + "，实际 " + (vectors == null ? 0 : vectors.size()));
            }
            int expectedDimension = vectors.get(0) == null ? 0 : vectors.get(0).length;
            if (expectedDimension == 0) {
                throw new IllegalStateException("embedding 返回空向量");
            }
            for (int i = 0; i < vectors.size(); i++) {
                if (vectors.get(i) == null || vectors.get(i).length != expectedDimension) {
                    throw new IllegalStateException("embedding 维度不一致，chunkIndex=" + i);
                }
            }
        }
        chunkRepository.replaceChunks(documentId, document.getSourceType(), document.getSourceId(),
                chunks, vectors, embeddingClient.modelId(), Instant.now());
        log.info("RAG indexed document: articleId={}, chunks={}, model={}",
                document.getSourceId(), chunks.size(), embeddingClient.modelId());
        return chunks.size();
    }

    private long requireDocumentId(RagDocument document) {
        return documentRepository.findIdBySource(document.getSourceType(), document.getSourceId())
                .orElseThrow(() -> new IllegalStateException("rag_document 不存在: " + document.getSourceType()
                        + "#" + document.getSourceId()));
    }

    private String rootMessage(Throwable throwable) {
        Throwable root = throwable;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName() + (root.getMessage() == null ? "" : ": " + root.getMessage());
    }

    public record IndexRebuildResult(
            int scannedDocuments,
            int indexedDocuments,
            int failedDocuments,
            long chunks,
            List<String> errors
    ) {
    }
}
