-- 仅在独立的空白 p1_model_eval 库中执行。先运行 p2-modeling-postgres.sql，复用其复合键反例。
CREATE TABLE p1_refunds (
    id INT PRIMARY KEY,
    line_id INT NOT NULL REFERENCES fct_line(line_id),
    dt DATE NOT NULL,
    refund_amount DECIMAL(18,2)
);
COMMENT ON TABLE p1_refunds IS '退回流水';
COMMENT ON COLUMN p1_refunds.refund_amount IS '退回金额（元）';
INSERT INTO p1_refunds VALUES
    (1, 1, '2026-12-11', 10),
    (2, 1, '2026-12-12', 5);

-- 将两条退回流水错误平铺到主单会扩大收款，独立求和应为 180 和 15。
SELECT SUM(order_amount) AS inflated_amount
FROM fct_line LEFT JOIN p1_refunds USING (line_id);
SELECT SUM(refund_amount) AS refunds FROM p1_refunds;
