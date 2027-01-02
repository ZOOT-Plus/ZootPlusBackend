-- 原 status 将激活状态与 JWT 数字权限混用。旧版本未提供管理员权限，
-- 所有已有账户默认普通用户，不根据旧数字权限自动授予管理能力。
ALTER TABLE "user" RENAME COLUMN status TO activated;
ALTER TABLE "user" ALTER COLUMN activated TYPE boolean USING (activated > 0);
ALTER TABLE "user" ADD COLUMN role text NOT NULL DEFAULT 'USER' CHECK (role IN ('USER', 'ADMIN'));

CREATE TABLE user_ban (
    id bigserial PRIMARY KEY,
    user_id bigint NOT NULL,
    banned_by bigint NOT NULL,
    reason text NOT NULL,
    banned_at timestamp(3) NOT NULL,
    unbanned_by bigint,
    unbanned_at timestamp(3)
);
CREATE UNIQUE INDEX idx_user_ban_active ON user_ban (user_id) WHERE unbanned_at IS NULL;

ALTER TABLE "user" ADD COLUMN ban_id bigint REFERENCES user_ban(id);
ALTER TABLE copilot ADD COLUMN ban_id bigint REFERENCES user_ban(id);
ALTER TABLE copilot ADD COLUMN moderation_updated_at timestamp(3);
ALTER TABLE copilot_set ADD COLUMN ban_id bigint REFERENCES user_ban(id);

CREATE INDEX idx_copilot_ban_id ON copilot(ban_id) WHERE ban_id IS NOT NULL;
CREATE INDEX idx_copilot_set_ban_id ON copilot_set(ban_id) WHERE ban_id IS NOT NULL;

CREATE TABLE user_ban_item (
    ban_id bigint NOT NULL REFERENCES user_ban(id),
    kind text NOT NULL CHECK (kind IN ('COPILOT', 'SET')),
    target_id bigint NOT NULL,
    PRIMARY KEY (ban_id, kind, target_id)
);
