package com.cinema.shared.protocol;

import java.io.ObjectInputFilter;
import java.util.Set;

/**
 * Bộ lọc giải tuần tự hóa (ObjectInputFilter) chống tấn công Java Deserialization
 * bằng cách chỉ cho phép các lớp trong com.cinema.shared.* và kiểu dữ liệu an toàn tối thiểu của JDK.
 */
public final class SerializationFilter {

    private static final int MAX_DEPTH = 20;
    private static final long MAX_ARRAY_LENGTH = 10_000L;

    private static final Set<String> ALLOWED_JDK_CLASSES = Set.of(
            "java.lang.String",
            "java.lang.Boolean",
            "java.lang.Number",
            "java.lang.Integer",
            "java.lang.Long",
            "java.lang.Double",
            "java.lang.Float",
            "java.lang.Enum",
            "java.math.BigDecimal",
            "java.math.BigInteger",
            "java.time.Ser",
            "java.time.Instant",
            "java.time.LocalDateTime",
            "java.time.LocalDate",
            "java.time.LocalTime",
            "java.time.ZoneOffset",
            "java.util.ArrayList",
            "java.util.CollSer",
            "java.util.ImmutableCollections$List12",
            "java.util.ImmutableCollections$ListN",
            "java.util.ImmutableCollections$Set12",
            "java.util.ImmutableCollections$SetN",
            "java.util.ImmutableCollections$Map1",
            "java.util.ImmutableCollections$MapN",
            "java.util.Collections$EmptyList",
            "java.util.Collections$SingletonList",
            "java.util.Collections$UnmodifiableList",
            "java.util.Collections$UnmodifiableRandomAccessList"
    );

    private SerializationFilter() {
    }

    public static ObjectInputFilter createProtocolFilter() {
        return filterInfo -> {
            // Không giới hạn streamBytes và references vì cả hai đều tích lũy suốt vòng đời kết nối
            // (không reset khi oos.reset()). Giữ depth và arrayLength để chống đệ quy sâu và mảng khổng lồ.
            if (filterInfo.depth() > MAX_DEPTH || filterInfo.arrayLength() > MAX_ARRAY_LENGTH) {
                return ObjectInputFilter.Status.REJECTED;
            }

            Class<?> serialClass = filterInfo.serialClass();
            if (serialClass == null) {
                return ObjectInputFilter.Status.UNDECIDED;
            }

            boolean isArray = serialClass.isArray();
            Class<?> target = serialClass;
            while (target.isArray()) {
                target = target.getComponentType();
            }

            if (target.isPrimitive() || (isArray && target == Object.class)) {
                return ObjectInputFilter.Status.ALLOWED;
            }

            String className = target.getName();
            if (className.startsWith("com.cinema.shared.") || ALLOWED_JDK_CLASSES.contains(className)) {
                return ObjectInputFilter.Status.ALLOWED;
            }

            return ObjectInputFilter.Status.REJECTED;
        };
    }
}
