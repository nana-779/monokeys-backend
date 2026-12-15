-- 기존 product_image 테이블에 image_role 컬럼을 안전하게 추가하고 기본값을 채우는 마이그레이션 스크립트입니다.
-- (spring.jpa.hibernate.ddl-auto=none 환경이므로 배포 전 공유 DB/로컬 DB에 1회 적용합니다.)

-- 1. 기존 행에도 DEFAULT('DEFAULT')가 자동 채워지도록 NOT NULL DEFAULT로 컬럼 추가
ALTER TABLE product_image
  ADD COLUMN image_role VARCHAR(30) NOT NULL DEFAULT 'DEFAULT'
  COMMENT '이미지 역할 (DEFAULT: 일반, MOUNTED_PREVIEW: 장착 예시)';

-- 2. 방어적 백필 (혹시 NULL 또는 빈 값이 있는 행이 존재할 경우 기본값 보정)
UPDATE product_image
   SET image_role = 'DEFAULT'
 WHERE image_role IS NULL
    OR image_role = '';
