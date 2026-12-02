package com.czc.crud.config;


import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import org.apache.ibatis.reflection.MetaObject;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

@Component
public class MyMetaObjectHandler implements MetaObjectHandler {

    @Override
    public void insertFill(MetaObject metaObject) {
        strictInsertFill(metaObject, "createdAt", LocalDateTime.class, LocalDateTime.now());
        strictInsertFill(metaObject, "updatedAt", LocalDateTime.class, LocalDateTime.now());
    }

    @Override
    public void updateFill(MetaObject metaObject) {
        // 必须强制覆盖，不能用 strictUpdateFill。
        // strictUpdateFill 内部会先判断字段是否为 null，非 null 就跳过；
        // 而 update() 传入的实体是从库里查出来的，updatedAt 已有旧值，
        // 于是填充被跳过，旧值被显式写进 SET 子句，把数据库的
        // ON UPDATE CURRENT_TIMESTAMP 也一起挡掉了，updated_at 就永远停在创建时间。
        setFieldValByName("updatedAt", LocalDateTime.now(), metaObject);
    }
}
