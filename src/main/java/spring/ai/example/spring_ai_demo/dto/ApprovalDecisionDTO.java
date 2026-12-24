package spring.ai.example.spring_ai_demo.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class ApprovalDecisionDTO {

    @Size(max = 500, message = "审批意见最多 500 个字符")
    private String comment;
}
