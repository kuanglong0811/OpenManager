/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.music

import java.util.Locale

/** What the person reads, in the languages of the app: English, Spanish, Chinese, Russian, Portuguese, Indonesian and Vietnamese. */
internal enum class MusicTexts(private vararg val texts: String) {
    HOME("Home", "Inicio", "首页", "Главная", "Início", "Beranda", "Trang chủ"),
    SEARCH("Search", "Buscar", "搜索", "Поиск", "Buscar", "Cari", "Tìm kiếm"),
    LIBRARY("Library", "Biblioteca", "音乐库", "Медиатека", "Biblioteca", "Koleksi", "Thư viện"),
    QUICK_PICKS("Quick picks", "Selección rápida", "快速挑选", "Быстрый выбор", "Seleção rápida", "Pilihan cepat", "Chọn nhanh"),
    PLAY_ALL("Play all", "Reproducir todo", "全部播放", "Воспроизвести все", "Tocar tudo", "Putar semua", "Phát tất cả"),
    SHUFFLE("Shuffle", "Aleatorio", "随机播放", "Вперемешку", "Aleatório", "Acak", "Phát ngẫu nhiên"),
    HINT("Songs, albums, artists…", "Canciones, álbumes, artistas…", "歌曲、专辑、歌手…", "Песни, альбомы, исполнители…", "Músicas, álbuns, artistas…", "Lagu, album, artis…", "Bài hát, album, nghệ sĩ…"),
    SONGS("Songs", "Canciones", "歌曲", "Песни", "Músicas", "Lagu", "Bài hát"),
    ALBUMS("Albums", "Álbumes", "专辑", "Альбомы", "Álbuns", "Album", "Album"),
    ARTISTS("Artists", "Artistas", "歌手", "Исполнители", "Artistas", "Artis", "Nghệ sĩ"),
    PLAYLISTS("Playlists", "Listas", "歌单", "Плейлисты", "Playlists", "Playlist", "Danh sách phát"),
    FAVORITES("Favorites", "Favoritas", "收藏", "Избранное", "Favoritas", "Favorit", "Yêu thích"),
    HISTORY("Recently played", "Escuchadas hace poco", "最近播放", "Недавние", "Tocadas recentemente", "Baru diputar", "Nghe gần đây"),
    ON_PHONE("Music on this phone", "Música de este teléfono", "本机音乐", "Музыка на телефоне", "Música deste telefone", "Musik di ponsel ini", "Nhạc trên điện thoại này"),
    MY_PLAYLISTS("My playlists", "Mis listas", "我的歌单", "Мои плейлисты", "Minhas playlists", "Playlist saya", "Danh sách của tôi"),
    NEW_PLAYLIST("New playlist", "Nueva lista", "新建歌单", "Новый плейлист", "Nova playlist", "Playlist baru", "Danh sách mới"),
    NAME("Name", "Nombre", "名称", "Название", "Nome", "Nama", "Tên"),
    COUNT("Songs: %s", "Canciones: %s", "歌曲：%s", "Песен: %s", "Músicas: %s", "Lagu: %s", "Bài hát: %s"),
    PLAY_NEXT("Play next", "Reproducir a continuación", "下一首播放", "Играть следующей", "Tocar a seguir", "Putar berikutnya", "Phát tiếp theo"),
    ADD_TO_QUEUE("Add to the queue", "Añadir a la cola", "添加到播放队列", "Добавить в очередь", "Adicionar à fila", "Tambah ke antrean", "Thêm vào hàng đợi"),
    ADD_TO_PLAYLIST("Add to a playlist", "Añadir a una lista", "添加到歌单", "Добавить в плейлист", "Adicionar a uma playlist", "Tambah ke playlist", "Thêm vào danh sách"),
    ADD_FAVORITE("Add to favorites", "Añadir a favoritas", "添加到收藏", "Добавить в избранное", "Adicionar às favoritas", "Tambah ke favorit", "Thêm vào yêu thích"),
    REMOVE_FAVORITE("Remove from favorites", "Quitar de favoritas", "取消收藏", "Убрать из избранного", "Remover das favoritas", "Hapus dari favorit", "Bỏ yêu thích"),
    REMOVE_FROM_PLAYLIST("Remove from this playlist", "Quitar de esta lista", "从此歌单移除", "Убрать из плейлиста", "Remover desta playlist", "Hapus dari playlist ini", "Xóa khỏi danh sách này"),
    RADIO("Start radio", "Iniciar radio", "开始电台", "Включить радио", "Iniciar rádio", "Mulai radio", "Phát radio"),
    ADDED("Added: %s", "Añadidas: %s", "已添加：%s", "Добавлено: %s", "Adicionadas: %s", "Ditambahkan: %s", "Đã thêm: %s"),
    ALREADY("It was already there", "Ya estaba en la lista", "已在其中", "Уже есть в списке", "Já estava na lista", "Sudah ada", "Đã có sẵn"),
    RENAME("Rename", "Renombrar", "重命名", "Переименовать", "Renomear", "Ganti nama", "Đổi tên"),
    DELETE("Delete", "Eliminar", "删除", "Удалить", "Excluir", "Hapus", "Xóa"),
    DELETE_ASK("The list is deleted, not the songs.", "Se elimina la lista, no las canciones.", "仅删除歌单，不删除歌曲。", "Удалится список, а не песни.", "A lista é excluída, não as músicas.", "Yang dihapus daftarnya, bukan lagunya.", "Chỉ xóa danh sách, không xóa bài hát."),
    CLEAR("Clear", "Vaciar", "清空", "Очистить", "Limpar", "Kosongkan", "Xóa hết"),
    ENDLESS("Keep playing similar songs", "Seguir con canciones parecidas", "继续播放相似歌曲", "Продолжать похожими песнями", "Continuar com músicas parecidas", "Lanjutkan dengan lagu serupa", "Phát tiếp bài tương tự"),
    LIGHT("Use less data", "Gastar menos datos", "节省流量", "Экономить трафик", "Usar menos dados", "Hemat data", "Tiết kiệm dữ liệu"),
    LIGHT_D("Smaller audio, about 50 kbps", "Audio más ligero, unos 50 kbps", "较小的音频，约 50 kbps", "Звук легче, около 50 кбит/с", "Áudio mais leve, cerca de 50 kbps", "Audio lebih kecil, sekitar 50 kbps", "Âm thanh nhẹ hơn, khoảng 50 kbps"),
    NOTHING("Nothing here yet", "Todavía no hay nada", "暂无内容", "Пока ничего нет", "Ainda não há nada", "Belum ada apa-apa", "Chưa có gì"),
    NOT_FOUND("Nothing found", "No se encontró nada", "未找到结果", "Ничего не найдено", "Nada encontrado", "Tidak ditemukan", "Không tìm thấy"),
    OFFLINE("There is no connection to YouTube Music", "No hay conexión con YouTube Music", "无法连接 YouTube Music", "Нет связи с YouTube Music", "Sem conexão com o YouTube Music", "Tidak ada koneksi ke YouTube Music", "Không có kết nối với YouTube Music"),
    RETRY("Try again", "Reintentar", "重试", "Повторить", "Tentar de novo", "Coba lagi", "Thử lại"),
    REFRESH("Refresh", "Actualizar", "刷新", "Обновить", "Atualizar", "Segarkan", "Làm mới"),
    OPTIONS("Options", "Opciones", "选项", "Параметры", "Opções", "Opsi", "Tùy chọn"),
    BACK("Back", "Atrás", "返回", "Назад", "Voltar", "Kembali", "Quay lại"),
    ABOUT("Unofficial. Based on Prism (GPL-3.0). Lyrics from LRCLIB.", "No es oficial. Basado en Prism (GPL-3.0). Letras de LRCLIB.", "非官方。基于 Prism（GPL-3.0）。歌词来自 LRCLIB。", "Неофициально. На основе Prism (GPL-3.0). Тексты — LRCLIB.", "Não oficial. Baseado no Prism (GPL-3.0). Letras do LRCLIB.", "Tidak resmi. Berbasis Prism (GPL-3.0). Lirik dari LRCLIB.", "Không chính thức. Dựa trên Prism (GPL-3.0). Lời từ LRCLIB."),
    SIGN_IN("Sign in to YouTube Music", "Iniciar sesión en YouTube Music", "登录 YouTube Music", "Войти в YouTube Music", "Entrar no YouTube Music", "Masuk ke YouTube Music", "Đăng nhập YouTube Music"),
    SIGN_IN_D("Optional: your quick picks, playlists and liked songs", "Opcional: tu selección rápida, tus listas y las canciones que te gustan", "可选：你的快速挑选、歌单和喜欢的歌曲", "Необязательно: ваш быстрый выбор, плейлисты и любимые песни", "Opcional: sua seleção rápida, playlists e músicas curtidas", "Opsional: pilihan cepat, playlist, dan lagu yang Anda sukai", "Tùy chọn: mục chọn nhanh, danh sách phát và bài hát bạn thích"),
    SIGN_IN_ASK("You sign in on the page of Google. OpenManager does not see your password: it keeps the session on this phone and only sends it to YouTube. It is an unofficial player, which YouTube does not support: you can also use it without an account.", "Inicias sesión en la página de Google. OpenManager no ve tu contraseña: guarda la sesión en este teléfono y solo la envía a YouTube. Es un reproductor no oficial, que YouTube no respalda: también puedes usarlo sin cuenta.", "你将在 Google 的页面上登录。OpenManager 看不到你的密码：会话只保存在本机，并且只发送给 YouTube。这是非官方播放器，YouTube 不提供支持；不登录也可以使用。", "Вход выполняется на странице Google. OpenManager не видит пароль: сеанс хранится на этом телефоне и отправляется только в YouTube. Это неофициальный плеер, YouTube его не поддерживает; им можно пользоваться и без аккаунта.", "Você entra na página do Google. O OpenManager não vê sua senha: guarda a sessão neste telefone e só a envia ao YouTube. É um player não oficial, sem suporte do YouTube: também dá para usar sem conta.", "Anda masuk di halaman Google. OpenManager tidak melihat sandi Anda: sesi disimpan di ponsel ini dan hanya dikirim ke YouTube. Ini pemutar tidak resmi yang tidak didukung YouTube: bisa juga dipakai tanpa akun.", "Bạn đăng nhập trên trang của Google. OpenManager không thấy mật khẩu: phiên được lưu trên điện thoại này và chỉ gửi tới YouTube. Đây là trình phát không chính thức, YouTube không hỗ trợ; bạn vẫn có thể dùng mà không cần tài khoản."),
    CONTINUE("Continue", "Continuar", "继续", "Продолжить", "Continuar", "Lanjutkan", "Tiếp tục"),
    SIGNING_IN("Signing in…", "Iniciando sesión…", "正在登录…", "Выполняется вход…", "Entrando…", "Sedang masuk…", "Đang đăng nhập…"),
    SIGNED_IN("Signed in: %s", "Sesión iniciada: %s", "已登录：%s", "Вход выполнен: %s", "Conectado: %s", "Sudah masuk: %s", "Đã đăng nhập: %s"),
    EXPIRED("The session has ended. Sign in again to see what is yours.", "La sesión ha caducado. Vuelve a iniciarla para ver lo tuyo.", "会话已过期。请重新登录以查看你的内容。", "Сеанс истёк. Войдите снова, чтобы увидеть своё.", "A sessão expirou. Entre de novo para ver o que é seu.", "Sesi telah berakhir. Masuk lagi untuk melihat milik Anda.", "Phiên đã hết hạn. Đăng nhập lại để xem nội dung của bạn."),
    SIGN_OUT("Sign out", "Cerrar sesión", "退出登录", "Выйти", "Sair", "Keluar", "Đăng xuất"),
    SIGN_OUT_ASK("The session is deleted from this phone. What is on it stays.", "La sesión se borra de este teléfono. Lo que hay guardado en él se queda.", "将从本机删除会话，已保存的内容会保留。", "Сеанс будет удалён с телефона. Сохранённое останется.", "A sessão é apagada deste telefone. O que está guardado nele fica.", "Sesi dihapus dari ponsel ini. Yang tersimpan tetap ada.", "Phiên sẽ bị xóa khỏi điện thoại này. Những gì đã lưu vẫn còn."),
    REPORT("Tell the account what I listen to", "Contar a la cuenta lo que escucho", "将播放记录同步到账号", "Сообщать аккаунту, что я слушаю", "Informar à conta o que ouço", "Beri tahu akun apa yang saya dengar", "Báo cho tài khoản những gì tôi nghe"),
    REPORT_D("Its recommendations come from that", "De ahí salen sus recomendaciones", "推荐内容由此而来", "На этом основаны её рекомендации", "É daí que vêm as recomendações", "Rekomendasinya berasal dari situ", "Các đề xuất dựa vào đó"),
    LIKED("Liked songs", "Canciones que te gustan", "喜欢的歌曲", "Любимые песни", "Músicas curtidas", "Lagu yang disukai", "Bài hát đã thích"),
    YOUR_PLAYLISTS("Playlists of the account", "Listas de la cuenta", "账号歌单", "Плейлисты аккаунта", "Playlists da conta", "Playlist akun", "Danh sách phát của tài khoản"),
    YOUR_ALBUMS("Albums of the account", "Álbumes de la cuenta", "账号专辑", "Альбомы аккаунта", "Álbuns da conta", "Album akun", "Album của tài khoản"),
    ON_HAND("Without a connection", "Sin conexión", "离线歌曲", "Без подключения", "Sem conexão", "Tanpa koneksi", "Ngoại tuyến"),
    ON_HAND_D("Songs: %s · %s MB", "Canciones: %s · %s MB", "歌曲：%s · %s MB", "Песен: %s · %s МБ", "Músicas: %s · %s MB", "Lagu: %s · %s MB", "Bài hát: %s · %s MB"),
    WAITING("Still to download: %s", "Por descargar: %s", "待下载：%s", "Осталось скачать: %s", "Falta baixar: %s", "Belum diunduh: %s", "Còn phải tải: %s"),
    AUTOMATIC("Automatic downloads", "Descargas automáticas", "自动下载", "Автоматические загрузки", "Downloads automáticos", "Unduhan otomatis", "Tự động tải xuống"),
    AUTOMATIC_D("The songs you are most likely to play, little by little and without notifications", "Las canciones que más probablemente pongas, poco a poco y sin notificaciones", "逐步下载你最可能播放的歌曲，不显示通知", "Песни, которые вы скорее всего включите, — понемногу и без уведомлений", "As músicas que você mais provavelmente vai tocar, aos poucos e sem notificações", "Lagu yang paling mungkin Anda putar, sedikit demi sedikit dan tanpa notifikasi", "Những bài bạn có khả năng nghe nhất, tải dần và không có thông báo"),
    AUTOMATIC_ASK("Leave on the phone, over Wi-Fi, the songs you are most likely to play? Up to %s MB, and what you no longer listen to is removed.", "¿Dejar en el teléfono, con Wi-Fi, las canciones que más probablemente pongas? Hasta %s MB, y se quita lo que dejes de escuchar.", "要在 Wi-Fi 下把你最可能播放的歌曲存到手机吗？最多 %s MB，不再听的会被移除。", "Сохранять на телефон по Wi-Fi песни, которые вы скорее всего включите? До %s МБ; то, что вы больше не слушаете, удаляется.", "Deixar no telefone, por Wi-Fi, as músicas que você mais provavelmente vai tocar? Até %s MB, e o que você deixar de ouvir é removido.", "Simpan di ponsel, lewat Wi-Fi, lagu yang paling mungkin Anda putar? Hingga %s MB, dan yang tidak lagi didengar dihapus.", "Lưu vào điện thoại, qua Wi-Fi, những bài bạn có khả năng nghe nhất? Tối đa %s MB, bài không còn nghe sẽ bị xóa."),
    YES("Yes", "Sí", "好", "Да", "Sim", "Ya", "Có"),
    NO("No", "No", "不用", "Нет", "Não", "Tidak", "Không"),
    ANY_NETWORK("Also with mobile data", "También con datos móviles", "也使用移动数据", "И по мобильной сети", "Também com dados móveis", "Juga dengan data seluler", "Cả bằng dữ liệu di động"),
    SPACE("Room for the automatic ones and the last heard", "Espacio para las automáticas y las últimas que escuches", "自动下载与最近播放的可用空间", "Место для автоматических и недавних", "Espaço para as automáticas e as últimas ouvidas", "Ruang untuk yang otomatis dan yang terakhir didengar", "Dung lượng cho bài tự động và bài nghe gần đây"),
    DOWNLOAD("Download", "Descargar", "下载", "Скачать", "Baixar", "Unduh", "Tải xuống"),
    REMOVE_DOWNLOAD("Remove the download", "Quitar la descarga", "移除下载", "Удалить загрузку", "Remover o download", "Hapus unduhan", "Xóa bản tải"),
    KEEP("Keep on the phone", "Tener en el teléfono", "保留在手机上", "Хранить на телефоне", "Manter no telefone", "Simpan di ponsel", "Giữ trên điện thoại"),
    KEEP_D("%s of %s", "%s de %s", "%s / %s", "%s из %s", "%s de %s", "%s dari %s", "%s / %s"),
    REMOVE_ALL("Remove all", "Quitar todas", "全部移除", "Удалить все", "Remover todas", "Hapus semua", "Xóa tất cả"),
    REMOVE_ALL_ASK("The downloaded songs are deleted from this phone.", "Se borran de este teléfono las canciones descargadas.", "将从本机删除已下载的歌曲。", "Скачанные песни будут удалены с телефона.", "As músicas baixadas são apagadas deste telefone.", "Lagu yang diunduh dihapus dari ponsel ini.", "Các bài đã tải sẽ bị xóa khỏi điện thoại này.");

    fun get(vararg values: Any): String {
        val language = Locale.getDefault().language
        // Android still calls Indonesian by its old code.
        val index = LANGUAGES.indexOf(if (language == "id") "in" else language).coerceAtLeast(0)
        return if (values.isEmpty()) texts[index] else String.format(Locale.ROOT, texts[index], *values)
    }

    internal val count: Int get() = texts.size

    companion object {
        internal val LANGUAGES = listOf("en", "es", "zh", "ru", "pt", "in", "vi")
    }
}
