package spring.ai.example.spring_ai_demo.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import spring.ai.example.spring_ai_demo.entity.ApprovalRequest;

@Mapper
public interface ApprovalRequestMapper extends BaseMapper<ApprovalRequest> {

    /**
     * 审批决策与执行都先锁住同一张审批单，防止并发重复执行或边审批边执行。
     */
    @Select("SELECT * FROM blog_approval_request WHERE id = #{id} FOR UPDATE")
    ApprovalRequest selectByIdForUpdate(@Param("id") Long id);
}
