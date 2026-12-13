-- 可复现压测基准造数脚本：向 hebao 注入 1 个压测临时部门、20 个并发压测账号与 5,000 笔报销单/发票
-- 所有压测数据均带明确标记（BXK6% / k6_emp_% / K6压测临时部），可用 benchmark-cleanup.sql 100% 无痕清理

SET NAMES utf8mb4 COLLATE utf8mb4_unicode_ci;
SET @pwd_hash = (SELECT password_hash FROM app_user WHERE username = 'employee' LIMIT 1);
SET @mgr_id = (SELECT id FROM app_user WHERE username = 'manager' LIMIT 1);

INSERT INTO department (name)
SELECT 'K6压测临时部'
WHERE NOT EXISTS (SELECT 1 FROM department WHERE name = 'K6压测临时部');

SET @k6_dept_id = (SELECT id FROM department WHERE name = 'K6压测临时部' LIMIT 1);
SET @cur_month = DATE_FORMAT(CONVERT_TZ(NOW(), '+00:00', '+08:00'), '%Y-%m');

INSERT INTO department_budget (department_id, budget_month, monthly_limit, frozen_amount, spent_amount, version, updated_at)
SELECT @k6_dept_id, @cur_month, 5000000.00, 0.00, 0.00, 0, NOW(6)
WHERE NOT EXISTS (
    SELECT 1 FROM department_budget WHERE department_id = @k6_dept_id AND budget_month = @cur_month
);

DROP PROCEDURE IF EXISTS sp_hebao_k6_seed;
DELIMITER $$
CREATE PROCEDURE sp_hebao_k6_seed()
BEGIN
    DECLARE i INT DEFAULT 1;
    DECLARE v_uid BIGINT;
    DECLARE v_claim_id BIGINT;
    DECLARE v_claim_no VARCHAR(16);
    DECLARE v_status VARCHAR(32);
    DECLARE v_type_id BIGINT;
    DECLARE v_amt DECIMAL(12,2);
    DECLARE v_sub DATETIME(6);
    DECLARE v_risk_lvl VARCHAR(16);
    DECLARE v_risk_score INT;
    DECLARE v_seller VARCHAR(128);
    DECLARE v_seller_tax VARCHAR(32);
    DECLARE v_existing INT;

    -- 1. 创建 20 个独立并发压测员工账号 (k6_emp_01 .. k6_emp_20)
    WHILE i <= 20 DO
        INSERT IGNORE INTO app_user (username, password_hash, display_name, role, department_id, manager_id, enabled, token_version)
        VALUES (
            CONCAT('k6_emp_', LPAD(i, 2, '0')),
            @pwd_hash,
            CONCAT('压测员工', LPAD(i, 2, '0')),
            'EMPLOYEE',
            @k6_dept_id,
            @mgr_id,
            1,
            0
        );
        SET i = i + 1;
    END WHILE;

    -- 2. 若已注入 5000 笔基准单则跳过重复造数
    SELECT COUNT(*) INTO v_existing FROM expense_claim WHERE claim_no LIKE 'BXK6%';
    IF v_existing < 5000 THEN
        SET i = v_existing + 1;
        START TRANSACTION;
        WHILE i <= 5000 DO
            SET v_claim_no = CONCAT('BXK6', LPAD(i, 6, '0'));
            SET v_uid = (SELECT id FROM app_user WHERE username = CONCAT('k6_emp_', LPAD(((i - 1) % 20) + 1, 2, '0')) LIMIT 1);
            SET v_type_id = ((i - 1) % 4) + 1;
            SET v_amt = ROUND(50 + ((i * 37) % 750) + ((i % 99) / 100.0), 2);
            SET v_sub = DATE_SUB(NOW(6), INTERVAL (i % 150) DAY);
            SET v_status = CASE (i % 10)
                WHEN 0 THEN 'PAID'
                WHEN 1 THEN 'PAID'
                WHEN 2 THEN 'PAID'
                WHEN 3 THEN 'PAID'
                WHEN 4 THEN 'APPROVED'
                WHEN 5 THEN 'PENDING_MANAGER'
                WHEN 6 THEN 'PENDING_MANAGER'
                WHEN 7 THEN 'PENDING_FINANCE'
                WHEN 8 THEN 'REJECTED'
                ELSE 'PAID'
            END;
            SET v_risk_lvl = CASE
                WHEN v_status = 'REJECTED' THEN 'REJECT'
                WHEN v_status = 'PENDING_FINANCE' THEN 'MANUAL'
                ELSE NULL
            END;
            SET v_risk_score = CASE
                WHEN v_status = 'REJECTED' THEN 60
                WHEN v_status = 'PENDING_FINANCE' THEN 25
                ELSE 0
            END;
            SET v_seller = CASE (i % 6)
                WHEN 0 THEN '上海滴滴出行科技有限公司'
                WHEN 1 THEN '上海美团点评餐饮有限公司'
                WHEN 2 THEN '华住酒店管理有限公司'
                WHEN 3 THEN '京东世纪信息技术有限公司'
                WHEN 4 THEN '中国铁路上海局集团有限公司'
                ELSE '上海云帆商贸有限公司'
            END;
            SET v_seller_tax = CONCAT('91310115MA1K', LPAD((i % 50) + 1, 5, '0'), 'X');

            INSERT INTO expense_claim (
                claim_no, user_id, expense_type_id, reason, claim_amount, status,
                submitted_at, updated_at, version, risk_score, highest_risk_level,
                current_approver_id, approval_stage, paid_at, payment_ref, budget_month, budget_state
            ) VALUES (
                v_claim_no, v_uid, v_type_id,
                CONCAT('[K6_BENCH] 基准压测单据 #', i, ' 常规业务差旅报销'),
                v_amt, v_status, v_sub, v_sub, 0, v_risk_score, v_risk_lvl,
                IF(v_status = 'PENDING_MANAGER', @mgr_id, NULL),
                IF(v_status = 'PENDING_MANAGER', 1, IF(v_status IN ('APPROVED', 'PAID'), 3, 0)),
                IF(v_status = 'PAID', v_sub, NULL),
                IF(v_status = 'PAID', CONCAT('K6BANK2026', LPAD(i, 6, '0')), NULL),
                DATE_FORMAT(v_sub, '%Y-%m'),
                IF(v_status IN ('APPROVED', 'PAID'), 'CONSUMED', IF(v_status = 'REJECTED', 'RELEASED', 'FROZEN'))
            );
            SET v_claim_id = LAST_INSERT_ID();

            INSERT INTO claim_item (claim_id, expense_type_id, amount, description, occurred_date)
            VALUES (v_claim_id, v_type_id, v_amt, CONCAT('[K6_BENCH] 明细 #', i), DATE(v_sub));

            INSERT INTO invoice (
                claim_id, file_object_key, file_sha256, content_type, normalized_no, occupy_flag,
                recognized_code, recognized_number, recognized_date,
                recognized_seller_name, recognized_seller_tax_no,
                recognized_buyer_name, recognized_buyer_tax_no,
                recognized_amount, recognized_tax, recognized_total,
                confirmed_number, confirmed_date, confirmed_seller_name, confirmed_seller_tax_no,
                confirmed_buyer_name, confirmed_buyer_tax_no, confirmed_total,
                file_original_name, tamper_risk_score
            ) VALUES (
                v_claim_id,
                CONCAT('k6-bench/inv-', LPAD(i, 6, '0'), '.pdf'),
                SHA2(CONCAT('k6-bench-sha-', i), 256),
                'application/pdf',
                CONCAT('K6#2631', LPAD(i, 10, '0')),
                IF(v_status = 'REJECTED', NULL, 1),
                '031002400111',
                CONCAT('2631', LPAD(i, 10, '0')),
                DATE(v_sub),
                v_seller, v_seller_tax,
                '星澜科技', '91310000MOCK00001X',
                ROUND(v_amt / 1.06, 2), v_amt - ROUND(v_amt / 1.06, 2), v_amt,
                CONCAT('2631', LPAD(i, 10, '0')), DATE(v_sub), v_seller, v_seller_tax,
                '星澜科技', '91310000MOCK00001X', v_amt,
                CONCAT('k6-bench-', i, '.pdf'),
                0
            );

            IF i % 500 = 0 THEN
                COMMIT;
                START TRANSACTION;
            END IF;
            SET i = i + 1;
        END WHILE;
        COMMIT;
    END IF;
END$$
DELIMITER ;

CALL sp_hebao_k6_seed();
DROP PROCEDURE IF EXISTS sp_hebao_k6_seed;
