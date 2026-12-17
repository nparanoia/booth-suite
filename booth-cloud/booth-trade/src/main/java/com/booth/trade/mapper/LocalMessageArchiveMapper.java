package com.booth.trade.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.booth.trade.entity.LocalMessageArchive;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface LocalMessageArchiveMapper extends BaseMapper<LocalMessageArchive> {

    @Insert("<script>INSERT IGNORE INTO local_message_archive (id, message_id, biz_type, biz_key, exchange, routing_key, payload, delay_ms, status, retry_count, next_retry_time, last_error, create_time, update_time, archived_time) SELECT id, message_id, biz_type, biz_key, exchange, routing_key, payload, delay_ms, status, retry_count, next_retry_time, last_error, create_time, update_time, NOW(3) FROM local_message WHERE status = 1 AND id IN <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach></script>")
    int archiveConfirmedByIds(@Param("ids") List<Long> ids);
}
