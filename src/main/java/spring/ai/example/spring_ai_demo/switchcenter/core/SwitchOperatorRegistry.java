package spring.ai.example.spring_ai_demo.switchcenter.core;

import org.springframework.stereotype.Component;
import spring.ai.example.spring_ai_demo.exception.BusinessException;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 切换类型注册表：启动时把所有 {@link SwitchOperator} Bean 收进来。
 *
 * <p>新增类型 = 新增一个 Bean，这里不用改一行代码。
 */
@Component
public class SwitchOperatorRegistry {

    private final Map<String, SwitchOperator> operators = new LinkedHashMap<>();

    public SwitchOperatorRegistry(List<SwitchOperator> beans) {
        for (SwitchOperator operator : beans) {
            SwitchOperator exists = operators.putIfAbsent(operator.bizType(), operator);
            if (exists != null) {
                throw new IllegalStateException("重复的切换类型 bizType=" + operator.bizType()
                        + "，冲突实现：" + exists.getClass().getName()
                        + " / " + operator.getClass().getName());
            }
        }
    }

    public Collection<SwitchOperator> all() {
        return operators.values();
    }

    public Optional<SwitchOperator> get(String bizType) {
        return bizType == null ? Optional.empty() : Optional.ofNullable(operators.get(bizType));
    }

    /** 找不到类型时抛业务异常，避免 Controller 里到处判空 */
    public SwitchOperator require(String bizType) {
        return get(bizType).orElseThrow(() ->
                new BusinessException(404, "不支持的切换类型：" + bizType));
    }
}
