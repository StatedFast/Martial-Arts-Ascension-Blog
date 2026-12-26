package spring.ai.example.spring_ai_demo.rag.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class IngestionReport {
    private String runId;
    private IngestionMode mode;
    private String status;
    private Instant startedAt;
    private Instant finishedAt;
    private int scanned;
    private int created;
    private int updated;
    private int skipped;
    private int removed;
    private int failed;
    private String errorMessage;
}
