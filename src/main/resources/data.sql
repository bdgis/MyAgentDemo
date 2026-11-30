-- ============================================================================
-- 演示种子数据：4 个用户、2 个小组。
--
-- 为什么不用 INSERT IGNORE：IGNORE 只挡「主键重复」，所以把某个种子用户删掉之后，
-- 下一次启动又会把他插回来——演示数据「复活」在生产里就是脏数据事故。
-- 这里改成「整表为空时才灌种子」：全新库开箱有演示数据，已有库永不被覆盖。
--
-- 生产环境应由统一登录 / 组织架构同步用户和小组，这个文件本就不该参与线上初始化；
-- 真要跳过它，打包时删掉或用 --spring.sql.init.data-locations= 覆盖即可。
-- ============================================================================

INSERT INTO ai_user (user_id, display_name, dept, enabled)
SELECT * FROM (
    SELECT 'mayanlei' AS a, '马艳磊' AS b, '运营结算部' AS c, 1 AS d UNION ALL
    SELECT 'zhangxiao',  '张晓',      '运营结算部', 1 UNION ALL
    SELECT 'liqiang',    '李强',      '风险管理部', 1 UNION ALL
    SELECT 'wangfang',   '王芳',      '平台技术部', 1
) seed
WHERE NOT EXISTS (SELECT 1 FROM ai_user);

INSERT INTO ai_group (group_id, name)
SELECT * FROM (
    SELECT 'grp_settlement' AS a, '结算组' AS b UNION ALL
    SELECT 'grp_risk',           '风控组'
) seed
WHERE NOT EXISTS (SELECT 1 FROM ai_group);

-- 马艳磊、张晓 同属结算组；李强 属风控组；王芳 不属任何组（用来验证「私有 skill 他人不可见」）
INSERT INTO ai_group_member (group_id, user_id)
SELECT * FROM (
    SELECT 'grp_settlement' AS a, 'mayanlei' AS b UNION ALL
    SELECT 'grp_settlement',      'zhangxiao' UNION ALL
    SELECT 'grp_risk',            'liqiang'
) seed
WHERE NOT EXISTS (SELECT 1 FROM ai_group_member);
