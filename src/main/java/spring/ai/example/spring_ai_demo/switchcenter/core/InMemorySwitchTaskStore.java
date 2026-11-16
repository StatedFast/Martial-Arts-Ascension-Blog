package spring.ai.example.spring_ai_demo.switchcenter.core;

import org.springframework.stereotype.Component;
import spring.ai.example.spring_ai_demo.switchcenter.model.SwitchTask;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存版任务仓库（演示用）。
 *
 * <p>并发约定：任务的 status / steps 由 {@link SwitchTaskService} 在
 * {@code synchronized (task)} 内修改；这里只负责存取容器本身。
 */
@Component
public class InMemorySwitchTaskStore implements SwitchTaskStore {

    private final Map<String, SwitchTask> tasks = new ConcurrentHashMap<>();

    @Override
    public void save(SwitchTask task) {
        tasks.put(task.getId(), task);
    }

    @Override
    public Optional<SwitchTask> find(String taskId) {
        return taskId == null ? Optional.empty() : Optional.ofNullable(tasks.get(taskId));
    }

    @Override
    public List<SwitchTask> listNewestFirst(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        return tasks.values().stream()
                .sorted(Comparator.comparing(SwitchTask::getCreatedAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(safeLimit)
                .toList();
    }
}
