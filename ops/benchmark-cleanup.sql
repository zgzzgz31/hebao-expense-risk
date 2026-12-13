SET NAMES utf8mb4 COLLATE utf8mb4_unicode_ci;
-- 100% 无痕清理压测基准数据与压测临时部门/账号，保障在线业务库干净
DROP TEMPORARY TABLE IF EXISTS tmp_k6_users;
CREATE TEMPORARY TABLE tmp_k6_users AS
SELECT id FROM app_user WHERE username LIKE 'k6_emp_%';

DROP TEMPORARY TABLE IF EXISTS tmp_k6_claims;
CREATE TEMPORARY TABLE tmp_k6_claims AS
SELECT id FROM expense_claim
WHERE claim_no LIKE 'BXK6%'
   OR reason LIKE '[K6_BENCH]%'
   OR user_id IN (SELECT id FROM tmp_k6_users);

DELETE FROM risk_hit WHERE claim_id IN (SELECT id FROM tmp_k6_claims);
DELETE FROM operation_log WHERE claim_id IN (SELECT id FROM tmp_k6_claims) OR operator_id IN (SELECT id FROM tmp_k6_users);
DELETE FROM notification WHERE claim_id IN (SELECT id FROM tmp_k6_claims) OR user_id IN (SELECT id FROM tmp_k6_users);
DELETE FROM outbox_event WHERE aggregate_id IN (SELECT id FROM tmp_k6_claims);
DELETE FROM invoice_wallet WHERE claim_id IN (SELECT id FROM tmp_k6_claims) OR user_id IN (SELECT id FROM tmp_k6_users);
DELETE FROM claim_item WHERE claim_id IN (SELECT id FROM tmp_k6_claims);
DELETE FROM invoice WHERE claim_id IN (SELECT id FROM tmp_k6_claims);
DELETE FROM uploaded_file
WHERE claim_id IN (SELECT id FROM tmp_k6_claims)
   OR uploader_id IN (SELECT id FROM tmp_k6_users)
   OR original_name LIKE 'k6-bench%';
DELETE FROM expense_claim WHERE id IN (SELECT id FROM tmp_k6_claims);
DELETE FROM app_user WHERE id IN (SELECT id FROM tmp_k6_users);
DELETE FROM department_budget WHERE department_id IN (SELECT id FROM department WHERE name = 'K6压测临时部');
DELETE FROM department WHERE name = 'K6压测临时部';

DROP TEMPORARY TABLE IF EXISTS tmp_k6_claims;
DROP TEMPORARY TABLE IF EXISTS tmp_k6_users;
