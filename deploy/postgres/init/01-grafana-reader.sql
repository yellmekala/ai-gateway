-- Demonstration only. The role Grafana's cost panel uses: it can log in, it cannot write, and it is granted SELECT on
-- exactly one table (usage_agg.usage_rollup) by the grafana-grants service once the aggregator has created it.
CREATE ROLE grafana_reader LOGIN PASSWORD 'grafana_reader';
ALTER ROLE grafana_reader SET default_transaction_read_only = on;
GRANT CONNECT ON DATABASE gateway TO grafana_reader;
