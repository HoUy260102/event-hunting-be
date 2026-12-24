package com.example.event.constant;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public enum ErrorCode {
    TOKEN_EXPIRED(HttpStatus.UNAUTHORIZED, "Token đã hết hạn."),
    TOKEN_INVALID(HttpStatus.UNAUTHORIZED, "Token không hợp lệ."),
    TOKEN_SIGNATURE_INVALID(HttpStatus.UNAUTHORIZED, "Token có chữ ký không hợp lệ."),
    TOKEN_MALFORMED(HttpStatus.BAD_REQUEST, "Token bị chỉnh sửa (malformed)."),
    TOKEN_UNSUPPORTED(HttpStatus.BAD_REQUEST, "Loại token không được hỗ trợ."),
    TOKEN_TYPE_INVALID(HttpStatus.FORBIDDEN, "Token type không hợp lệ, cần ACCESS token."),
    TOKEN_ILLEGAL_ARGUMENT(HttpStatus.BAD_REQUEST, "Token rỗng hoặc invalid."),

    LOGIN_BLOCKED(HttpStatus.TOO_MANY_REQUESTS, "Tài khoản tạm thời bị khóa do đăng nhập thất bại nhiều lần."),

    PERMISSION_EXISTS(HttpStatus.BAD_REQUEST, "Permission này đã tồn tại."),
    PERMISSION_NOT_FOUND(HttpStatus.NOT_FOUND, "Không tìm thấy permission."),

    ROLE_EXISTS(HttpStatus.BAD_REQUEST, "Role này đã tồn tại."),
    ROLE_NOT_FOUND(HttpStatus.BAD_REQUEST, "Role này không tồn tại."),

    USER_NOT_FOUND(HttpStatus.BAD_REQUEST, "User này không tồn tại."),
    USER_EXISTS(HttpStatus.BAD_REQUEST, "User này đã tồn tại."),
    ACCOUNT_REGISTERED_WITH_GOOGLE(HttpStatus.CONFLICT, "Tài khoản này đã đăng ký bằng Google. Vui lòng đăng nhập bằng Google."),
    USER_VERIFIED(HttpStatus.BAD_REQUEST, "User này đã xác thực."),
    USER_NOT_VERIFIED(HttpStatus.BAD_REQUEST, "User này chưa được xác thực."),
    USER_ALREADY_DELETED(HttpStatus.BAD_REQUEST, "User này đã nằm trong thùng rác."),
    USER_NOT_IN_TRASH(HttpStatus.BAD_REQUEST, "User hiện không ở trạng thái chờ khôi phục."),
    USER_BLOCKED(HttpStatus.FORBIDDEN, "Tài khoản của bạn đã bị khóa. Vui lòng liên hệ quản trị viên."),
    USER_INACTIVE(HttpStatus.FORBIDDEN, "Tài khoản của bạn đang tạm ngưng hoạt động."),
    USER_HAS_RESERVATIONS(HttpStatus.BAD_REQUEST, "Không thể xóa người dùng này vì đang có đơn đặt chỗ."),
    EVENT_HAS_RESERVATIONS(HttpStatus.BAD_REQUEST, "Không thể xóa sự kiện này vì đang có đơn đặt chỗ."),
    EVENT_HAS_RESERVATIONS_CANNOT_CHANGE_TO_DRAFT(HttpStatus.BAD_REQUEST, "Không thể chuyển sự kiện về bản nháp vì đã phát sinh giao dịch đặt chỗ."),
    VOUCHER_HAS_RESERVATIONS(HttpStatus.BAD_REQUEST, "Không thể xóa khuyến mãi này vì đã được áp dụng trong đơn đặt chỗ."),

    PASSWORD_MISMATCH(HttpStatus.BAD_REQUEST,"Mật khẩu xác nhận không khớp."),
    CURRENT_PASSWORD_INCORRECT(HttpStatus.BAD_REQUEST, "Mật khẩu hiện tại không chính xác."),
    OTP_INVALID(HttpStatus.BAD_REQUEST, "Mã xác thực OTP không chính xác."),
    OTP_EXPIRED(HttpStatus.BAD_REQUEST, "Mã OTP đã hết hạn (quá 5 phút). Vui lòng gửi lại mã mới."),
    RESET_TOKEN_INVALID(HttpStatus.BAD_REQUEST, "Phiên đặt lại mật khẩu không hợp lệ hoặc đã hết hạn. Vui lòng thử lại từ đầu."),
    OTP_NOT_VERIFIED(HttpStatus.FORBIDDEN, "Bạn chưa hoàn tất xác thực OTP."),
    NEW_PASSWORD_SAME_AS_OLD(HttpStatus.BAD_REQUEST, "Mật khẩu mới không được trùng với mật khẩu cũ."),
    OTP_RESEND_COOLDOWN(HttpStatus.TOO_MANY_REQUESTS, "Vui lòng đợi 60 giây trước khi yêu cầu gửi lại mã OTP."),
    RESEND_VERIFY_COOLDOWN(HttpStatus.TOO_MANY_REQUESTS, "Vui lòng đợi 60 giây trước khi yêu cầu gửi lại email xác thực."),
    GOOGLE_ACCOUNT_CANNOT_CHANGE_PASSWORD(HttpStatus.BAD_REQUEST, "Tài khoản đăng nhập bằng Google không thể đổi mật khẩu."),

    INVALID_FILE_EXTENSION(HttpStatus.BAD_REQUEST, "Đuôi file không được hỗ trợ."),
    INVALID_FILE_MIME_TYPE(HttpStatus.BAD_REQUEST, "Nội dung file không hợp lệ."),
    FILE_TOO_LARGE(HttpStatus.BAD_REQUEST, "Kích thước file vượt quá giới hạn."),
    FILE_NOT_FOUND(HttpStatus.NOT_FOUND, "Không tìm thấy file."),
    INVALID_FILE_TYPE(HttpStatus.BAD_REQUEST, "Kiểu file không hợp lệ."),
    UPLOAD_FAILED(HttpStatus.INTERNAL_SERVER_ERROR, "Lỗi xảy ra trong quá trình upload lên Cloudinary."),

    CATEGORY_EXISTS(HttpStatus.BAD_REQUEST, "Tên hoặc đường dẫn danh mục đã tồn tại."),
    CATEGORY_NOT_FOUND(HttpStatus.NOT_FOUND, "Danh mục không tồn tại trên hệ thống."),
    CATEGORY_ALREADY_DELETED(HttpStatus.BAD_REQUEST, "Danh mục này đã nằm trong thùng rác."),
    CATEGORY_HAS_EVENTS(HttpStatus.BAD_REQUEST, "Không thể xóa danh mục này vì đang có sự kiện thuộc danh mục."),
    CATEGORY_NOT_IN_TRASH(HttpStatus.BAD_REQUEST, "Danh mục hiện không ở trạng thái chờ khôi phục."),
    CATEGORY_STATUS_INVALID(HttpStatus.BAD_REQUEST, "Trạng thái không hợp lệ."),

    SHOWS_VALIDATION_ERROR(HttpStatus.BAD_REQUEST, "Dữ liệu suất diễn không hợp lệ."),
    CONCURRENT_UPDATE(HttpStatus.CONFLICT, "Dữ liệu đã được cập nhật bởi một người khác. Vui lòng tải lại trang và thử lại."),
    SHOW_NOT_FOUND(HttpStatus.NOT_FOUND, "Không tìm thấy được show."),
    INVALID_EVENT_SHOW_RELATION(HttpStatus.BAD_REQUEST, "Suất diễn không thuộc sự kiện này."),
    INVALID_STATUS_TRANSITION(HttpStatus.BAD_REQUEST, "Chuyển đổi trạng thái không hợp lệ"),
    SHOW_HAS_RESERVATIONS(HttpStatus.BAD_REQUEST, "Không thể xóa suất diễn này vì đang có đơn đặt chỗ."),
    CANNOT_DELETE_APPROVED_OR_PUBLISHED_SHOW(HttpStatus.BAD_REQUEST, "Không thể xóa suất diễn của sự kiện đã được duyệt hoặc công bố."),
    ONLY_DRAFT_SHOW_CAN_BE_DELETED(HttpStatus.BAD_REQUEST, "Chỉ có suất diễn ở trạng thái bản nháp mới được phép xóa."),
    SHOW_ALREADY_CANCELLED(HttpStatus.BAD_REQUEST, "Suất diễn đã bị hủy, không thể chỉnh sửa"),
    SHOW_CANCELLED(HttpStatus.GONE, "Sự kiện đã bị hủy. Vui lòng kiểm tra thông báo để biết thêm chi tiết về việc hoàn tiền."),
    SHOW_POSTPONED(HttpStatus.BAD_REQUEST, "Sự kiện đang tạm hoãn và không tiếp nhận đặt vé mới tại thời điểm này."),
    SHOW_ENDED(HttpStatus.BAD_REQUEST, "Sự kiện này đã kết thúc."),
    SHOW_NOT_AVAILABLE(HttpStatus.BAD_REQUEST, "Hiện tại sự kiện này chưa sẵn sàng để mở bán vé. Vui lòng quay lại sau."),

    EVENT_VALIDATION_ERROR(HttpStatus.BAD_REQUEST, "Dữ liệu sự kiện không hợp lệ."),
    EVENT_NOT_FOUND(HttpStatus.NOT_FOUND, "Không tìm thấy được event."),
    EVENT_NOT_PENDING(HttpStatus.BAD_REQUEST, "Sự kiện không ở trạng thái chờ duyệt."),
    EVENT_NOT_PUBLISHED(HttpStatus.BAD_REQUEST, "Sự kiện không ở trạng thái công khai."),
    CANNOT_DELETE_APPROVED_OR_PUBLISHED_EVENT(HttpStatus.BAD_REQUEST, "Không thể xóa sự kiện đã được duyệt hoặc công bố."),

    TICKET_TYPE_NOT_FOUND(HttpStatus.NOT_FOUND, "Không tìm thấy được ticket type."),
    TICKET_TYPE_IN_ACTIVE(HttpStatus.BAD_REQUEST, "Loại vé này đã ngưng hoạt động."),
    TICKET_TYPE_SUSPENDED(HttpStatus.BAD_REQUEST, "Loại vé đang tạm hoãn và không tiếp nhận đặt vé mới tại thời điểm này."),
    TICKET_TYPE_NOT_AVAILABLE(HttpStatus.BAD_REQUEST, "Hiện tại loại vé này chưa sẵn sàng để mở bán vé. Vui lòng quay lại sau."),
    TICKET_TYPE_SOLD_OUT(HttpStatus.BAD_REQUEST, ""),

    TICKET_TIER_NOT_FOUND(HttpStatus.NOT_FOUND, "Không tìm thấy được ticket tier."),
    TICKET_TIER_IN_ACTIVE(HttpStatus.BAD_REQUEST, "Hạng vé này đã ngưng hoạt động."),
    TICKET_TIER_SUSPENDED(HttpStatus.BAD_REQUEST, "Hạng vé đang tạm hoãn và không tiếp nhận đặt vé mới tại thời điểm này."),
    TICKET_TIER_NOT_AVAILABLE(HttpStatus.BAD_REQUEST, "Hiện tại hạng vé này chưa sẵn sàng để mở bán vé. Vui lòng quay lại sau."),
    TICKET_TIER_SOLD_OUT(HttpStatus.BAD_REQUEST, ""),

    TOTAL_QUANTITY_LESS_THAN_SOLD(HttpStatus.BAD_REQUEST, "Tổng số lượng vé không được nhỏ hơn số lượng vé đã bán"),
    LIMIT_QUANTITY_LESS_THAN_SOLD(HttpStatus.BAD_REQUEST, "Tổng số lượng vé giới hạn không được nhỏ hơn số lượng vé đã bán"),
    SEATMAP_UPDATE_FORBIDDEN(HttpStatus.BAD_REQUEST, "Không thể thay đổi sơ đồ ghế vì sự kiện đã có vé được bán hoặc đã được cấu hình."),
    SEATMAP_TYPE_UPDATE_FORBIDDEN(HttpStatus.BAD_REQUEST, "Không thể thay đổi type sơ đồ ghế vì sự kiện đã có vé được bán hoặc đã được cấu hình."),
    SEATING_TYPE_UPDATE_FORBIDDEN(HttpStatus.BAD_REQUEST, "Không thể thay đổi seating type vì sự kiện đã có vé được bán hoặc đã được cấu hình."),

    RESERVATION_ALREADY_CANCELLED(HttpStatus.BAD_REQUEST, "Giữ chỗ này đã hủy."),
    RESERVATION_EXPIRED(HttpStatus.BAD_REQUEST, "Giữ chỗ này đã hết hạn."),
    RESERVATION_NOT_PAYABLE(HttpStatus.BAD_REQUEST, "Trạng thái giữ chỗ không hợp lệ."),
    RESERVATION_HAS_NO_ITEMS(HttpStatus.BAD_REQUEST, "Đơn đặt chỗ của bạn không có dịch vụ nào. Vui lòng kiểm tra lại."),
    RESERVATION_PENDING(HttpStatus.BAD_REQUEST, "Giữ chỗ này đang được xử lý."),
    RESERVATION_NOT_FOUND(HttpStatus.NOT_FOUND, "Không tìm thấy reservation."),
    RESERVATION_ALREADY_PAID(HttpStatus.BAD_REQUEST, "Reservation này đã được thanh toán."),
    RESERVATION_QUANTITY_EXCEEDED(HttpStatus.BAD_REQUEST, "Số lượng vé vượt quá giới hạn tối đa cho phép của mỗi đơn hàng."),
    RESERVATION_QUANTITY_MINIMUM_NOT_MET(HttpStatus.BAD_REQUEST, "Số lượng vé chưa đạt mức tối thiểu yêu cầu cho mỗi đơn hàng."),

    FAVORITE_ALREADY_EXISTS(HttpStatus.BAD_REQUEST, "Bạn đã lưu sự kiện này vào danh sách yêu thích rồi."),
    FAVORITE_NOT_FOUND(HttpStatus.BAD_REQUEST, "Sự kiện này không tồn tại trong danh sách yêu thích của bạn."),

    PAYMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "Không tìm thấy payment."),
    PAYMENT_NOT_AVAILABLE(HttpStatus.BAD_REQUEST, "Payment này không hợp lệ."),

    TICKET_TYPE_FULL(HttpStatus.BAD_REQUEST, "Loại vé đã hết số lượng tổng cho phép."),
    TICKET_TIER_FULL(HttpStatus.BAD_REQUEST, "Hạng vé đã đạt giới hạn tối đa cho khu vực này."),
    INVALID_QUANTITY(HttpStatus.BAD_REQUEST, "Số lượng vé không hợp lệ."),
    INVALID_AMOUNT(HttpStatus.BAD_REQUEST, "Số tiền không hợp lệ."),

    TICKET_NOT_FOUND(HttpStatus.NOT_FOUND, "Không tìm thấy được ticket."),
    TICKET_NOT_AVAILABLE(HttpStatus.BAD_REQUEST, "Vé không hợp lệ."),
    TICKET_ALREADY_CHECKED_IN(HttpStatus.BAD_REQUEST, "Vé này đã được check in."),
    NOT_ENOUGH_SEATS(HttpStatus.BAD_REQUEST, "Rất tiếc, không đủ số lượng ghế trống cho loại vé này."),
    SEAT_NOT_FOUND(HttpStatus.NOT_FOUND, "Không tìm thấy ghế."),
    SEAT_ALREADY_RESERVED(HttpStatus.CONFLICT, "Ghế đã có người đặt hoặc đang được giữ."),

    NOT_IN_QUEUE(HttpStatus.FORBIDDEN, "Bạn đang không ở trong hàng đợi vui lòng xếp hàng lại."),
    BUYING_SESSION_EXPIRED(HttpStatus.FORBIDDEN, "Bạn đã hết thời gian mua vé."),
    INVALID_QUEUE_TOKEN(HttpStatus.FORBIDDEN, "Bạn không có quyền vào trang này."),

    VOUCHER_VALIDATION_ERROR(HttpStatus.BAD_REQUEST, "Dữ liệu voucher không hợp lệ."),
    VOUCHER_CODE_EXISTS(HttpStatus.CONFLICT, "Dữ liệu voucher code bị trùng vui lòng đổi code."),
    VOUCHER_NOT_FOUND(HttpStatus.NOT_FOUND, "Dữ liệu voucher không tìm thấy."),
    VOUCHER_ALREADY_DELETED(HttpStatus.BAD_REQUEST, "Voucher này đã nằm trong thùng rác."),
    VOUCHER_NOT_IN_TRASH(HttpStatus.BAD_REQUEST, "Voucher hiện không ở trạng thái chờ khôi phục."),
    VOUCHER_EXHAUSTED(HttpStatus.BAD_REQUEST, "Voucher đã hết lượt sử dụng."),
    VOUCHER_NOT_ACTIVE(HttpStatus.BAD_REQUEST, "Voucher này hiện tại không hoạt động."),
    VOUCHER_NOT_STARTED(HttpStatus.BAD_REQUEST, "Thời gian áp dụng voucher chưa bắt đầu."),
    VOUCHER_EXPIRED(HttpStatus.BAD_REQUEST, "Voucher này hiện tại đã hết hạn sử dụng."),
    VOUCHER_NOT_APPLICABLE(HttpStatus.BAD_REQUEST, "Sự kiện không hỗ trợ voucher này."),
    VOUCHER_MIN_ORDER_NOT_MET(HttpStatus.BAD_REQUEST, "Đơn hàng có giá trị nhỏ hơn giá trị tối thiểu."),

    COMMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "Không tìm thấy bình luận."),
    COMMENT_LEVEL_EXCEEDED(HttpStatus.BAD_REQUEST, "Chỉ hỗ trợ tối đa 2 cấp bình luận."),
    IMAGE_LIMIT_EXCEEDED(HttpStatus.BAD_REQUEST, "Vượt quá giới hạn ảnh đính kèm cho mỗi bình luận (Tối đa 4 ảnh)."),
    COMMENT_EMPTY(HttpStatus.BAD_REQUEST, "Bình luận phải có nội dung chữ hoặc hình ảnh đi kèm."),

    ACCESS_DENIED(HttpStatus.FORBIDDEN, "Thông tin tài nguyên này không tồn tại hoặc bạn không có quyền truy cập."),
    UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "Bạn cần đăng nhập để thực hiện hành động này."),
    VALIDATION_ERROR(HttpStatus.BAD_REQUEST, "Dữ liệu không hợp lệ."),
    SYSTEM_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "Lỗi do hệ thống."),

    DUPLICATE_PAYMENT_REQUEST_IN_PROGRESS(HttpStatus.CONFLICT, "Yêu cầu tạo thanh toán đang được xử lý. Vui lòng không bấm liên tục và đợi trong giây lát."),
    RESERVATION_LOCK_FAILED(HttpStatus.CONFLICT, "Đơn đặt chỗ đang được xử lý. Vui lòng đợi trong giây lát và thử lại."),
    QDRANT_SYNC_LOCK_FAILED(HttpStatus.CONFLICT, "Sự kiện đang được đồng bộ sang Qdrant. Vui lòng thử lại sau giây lát."),
    SHOW_SYNCING_IN_PROGRESS(HttpStatus.SERVICE_UNAVAILABLE, "Suất diễn đang được đồng bộ tồn kho trong giây lát. Vui lòng thử lại sau 1-2 giây."),

    CAPTCHA_INVALID(HttpStatus.BAD_REQUEST, "Xác thực bảo vệ (Captcha) không hợp lệ hoặc đã hết hạn. Vui lòng thử lại."),
    CAPTCHA_REQUIRED(HttpStatus.BAD_REQUEST, "Vui lòng hoàn tất xác thực Captcha trước khi tham gia hàng đợi.");


    private final String message;
    private final HttpStatus httpStatus;
    ErrorCode(HttpStatus httpStatus, String message) {
        this.message = message;
        this.httpStatus = httpStatus;
    }
}
