-- 通知重試間隔。
-- 郵件伺服器中斷時，寄送失敗的通知依次數拉長間隔重試（最長約三小時）；
-- next_attempt_at 是下一次可以重試的時間，空值表示可立即寄送。
ALTER TABLE notifications ADD COLUMN next_attempt_at timestamptz;
