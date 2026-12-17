package com.booth.trade.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@TableName("local_message_archive")
public class LocalMessageArchive {

    @TableId(type = IdType.INPUT)
    private Long id;
    private String messageId;
    private String bizType;
    private String bizKey;
    private String exchange;
    private String routingKey;
    private String payload;
    private Long delayMs;
    private Integer status;
    private Integer retryCount;
    private LocalDateTime nextRetryTime;
    private String lastError;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
    private LocalDateTime archivedTime;
}
