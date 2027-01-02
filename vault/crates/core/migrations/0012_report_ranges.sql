-- Ordinary intervals use idx_raw_activity_time. Only intervals that cross
-- a text date can enter the padded window from before its lower bound.
CREATE INDEX IF NOT EXISTS idx_activity_cross_date ON raw_activity_samples(end_time, start_time)
    WHERE is_deleted = 0 AND substr(start_time,1,10) < substr(end_time,1,10);

-- An origin deletion can suppress children from any date.
CREATE INDEX IF NOT EXISTS idx_activity_deleted ON raw_activity_samples(ecosystem, origin_record_id)
    WHERE is_deleted = 1;

CREATE INDEX IF NOT EXISTS idx_activity_zero ON raw_activity_samples(start_time)
    WHERE is_deleted = 0 AND (int_value = 0 OR real_value = 0.0);

CREATE INDEX IF NOT EXISTS idx_sleep_skin_end ON raw_vital_samples(end_at_ms)
    WHERE is_deleted = 0 AND metric_type = 'skin_temperature' AND end_at_ms IS NOT NULL;
