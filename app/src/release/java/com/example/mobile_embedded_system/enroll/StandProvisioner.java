package com.example.mobile_embedded_system.enroll;

import android.content.Context;

/**
 * Провижининга стенда в release нет. Одноимённый класс в {@code src/debug} имеет тот же публичный API
 * и читает {@code provision.properties}; здесь метод всегда отвечает {@link Status#ABSENT} и не
 * обращается ни к файлам, ни к менеджеру подключения.
 */
public final class StandProvisioner {

    public static final String FILE_NAME = "provision.properties";

    public enum Status { PROVISIONED, ABSENT, INVALID }

    public static final class Result {
        private static final Result ABSENT_RESULT = new Result();

        private Result() {
        }

        public Status getStatus() {
            return Status.ABSENT;
        }

        public String getReason() {
            return "";
        }

        public boolean isLenientBinding() {
            return false;
        }

        @Override
        public String toString() {
            return "StandProvisioner.Result{ABSENT}";
        }
    }

    private StandProvisioner() {
    }

    public static Result provisionIfPresent(Context context, EnrollmentManager manager) {
        return Result.ABSENT_RESULT;
    }
}
