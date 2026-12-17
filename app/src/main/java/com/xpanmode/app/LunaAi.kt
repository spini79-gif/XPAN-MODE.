package com.xpanmode.app

import android.graphics.Bitmap
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh

/**
 * LUNA.4I - AI Color Suite (3 mạng nơ-ron 6→24→16→3 + kiểm soát phơi sáng thích ứng môi trường):
 * 1) Hassle Cinema (MODE_CINEMA, RMSE 0,66%): điện ảnh sâu khối, chân thực, bụi bặm + tối viền quang học.
 * 2) Vibrant       (MODE_VIBRANT, RMSE 0,57%): rực rỡ vừa phải theo cảnh/chủ thể, bảo vệ tông da tự nhiên.
 * 3) Real Color    (MODE_REAL, RMSE 0,32%): màu sát thực tế nhất, nhận diện & cân bằng WB đèn vàng/trắng lạnh/huỳnh quang,
 *    giữ chuẩn sắc đỏ và vàng ấm.
 *
 * Cả 3 chế độ đều tích hợp kiểm soát phơi sáng thích ứng môi trường trực tiếp vào bảng 3D-LUT 17×17×17 (~2 ms),
 * chống cháy sáng vùng đèn/trời và nâng sáng dịu vùng thiếu sáng với chi phí 0 ms thêm trên từng điểm ảnh.
 */
object LunaAi {

    const val MODE_NONE = 0
    const val MODE_CINEMA = 1
    const val MODE_VIBRANT = 2
    const val MODE_REAL = 3

    private val CIN_W1 = floatArrayOf(0.40871f, 0.32808f, 0.08321f, 0.36613f, 0.70198f, -0.21092f, -0.52024f, 1.21120f, 0.19166f, 0.88344f, -0.20151f, -0.21879f, -1.27034f, 0.76954f, 0.07898f, -0.83454f, -0.69378f, 0.12785f, -0.17822f, 0.09606f, -0.35111f, -0.52366f, -0.57890f, -0.45353f, 1.00559f, 0.20430f, -0.66179f, 0.73192f, -0.52455f, 0.93504f, 0.74436f, -0.04424f, 0.49761f, -1.15437f, 0.97556f, 0.48331f, -0.70420f, -0.15359f, 0.18712f, -0.99580f, -1.04022f, -0.70405f, -0.51850f, 1.19469f, -0.03756f, -1.03602f, -2.92293f, 0.88628f, 0.10276f, -1.25362f, 0.07159f, 0.15120f, 0.18318f, 0.05207f, 0.31853f, -0.09110f, -0.19944f, 0.97981f, -1.01500f, 0.63708f, 0.83162f, 1.82418f, -0.01358f, 0.99725f, 1.27256f, 0.14295f, 0.46358f, -0.09333f, 1.29967f, -0.24818f, -0.32045f, 0.07308f, -0.05060f, 0.01065f, 0.03072f, -0.02810f, 0.07736f, 0.05674f, 0.12220f, 0.20826f, 0.36575f, -0.00805f, -0.02194f, 0.38009f, 0.11064f, 0.07626f, -0.48229f, 0.06229f, -0.02203f, 0.16049f, -0.04237f, -0.08585f, 0.09157f, 0.00574f, -0.01876f, -0.16928f, 0.08338f, 0.06367f, 0.06248f, -0.06983f, 0.04579f, 0.04885f, 0.06767f, -0.10993f, 0.18629f, -0.08058f, 0.02123f, -0.05165f, 0.01499f, 0.08542f, -0.00491f, -0.04363f, -0.08392f, 0.01127f, 0.03309f, 0.09222f, -0.00312f, 0.06704f, 0.00607f, 0.07048f, 0.01853f, 0.02902f, 0.40747f, 0.00934f, 0.20441f, -0.01094f, 0.09665f, -0.06819f, -0.18516f, 0.00411f, 0.00238f, -1.72221f, -0.06684f, 0.17946f, -1.00017f, -0.01509f, 0.01644f, 0.60200f, -0.01062f, 0.68522f, 0.23134f, -0.00157f, 0.43551f, 0.03771f)
    private val CIN_B1 = floatArrayOf(-0.42375f, -0.05783f, 0.39534f, -0.69394f, 0.38376f, -0.10584f, 0.38024f, 0.25586f, 0.09876f, 0.10799f, 0.06351f, -0.87959f, -0.06642f, -0.03114f, 0.22108f, 0.16630f, -0.34640f, 0.07392f, 0.08058f, 0.06146f, 0.33010f, 0.73041f, -0.28005f, 0.14479f)
    private val CIN_W2 = floatArrayOf(0.14930f, -0.29858f, -0.41963f, 0.11060f, -0.30005f, 0.23638f, -0.93772f, -0.76357f, -0.73930f, -0.31949f, -0.23647f, -0.46324f, 0.03576f, -0.14296f, -0.40625f, -0.39703f, -0.18852f, 0.56174f, -0.22256f, 0.10892f, -0.09243f, -0.00978f, -0.14290f, 0.00490f, 0.28538f, 0.19998f, -0.12458f, 0.01526f, -0.39916f, -0.58220f, 0.11663f, 0.15830f, 0.23505f, 0.08637f, -0.51231f, -0.39034f, -0.53290f, 0.45905f, -0.27569f, -0.33249f, 0.59352f, -0.18535f, -0.10077f, -0.12533f, 0.10439f, 0.13466f, 0.54520f, 0.21491f, -0.09693f, 0.15276f, 0.22249f, -0.36144f, -0.33848f, -0.23894f, -1.02392f, -0.76712f, -0.32252f, -0.12865f, 0.37040f, 0.12544f, 0.59784f, 0.11643f, -0.48102f, -0.09119f, 0.28140f, -0.15691f, -0.29957f, 0.03290f, -0.07451f, -0.42330f, 0.49321f, -0.66176f, 0.13085f, -0.15452f, -0.47781f, -0.23576f, -0.16267f, -0.33556f, 0.30103f, -0.52390f, -0.01918f, -0.22173f, -0.33045f, 0.36167f, -0.54025f, 0.12764f, 0.14076f, 0.12726f, 0.47788f, 0.11897f, 0.45389f, -0.20538f, -0.71972f, 0.35997f, 0.93355f, -0.46070f, -0.00799f, -0.07575f, -0.41412f, -0.34643f, -0.35849f, -0.22001f, -0.13549f, 0.16618f, -0.69803f, 0.00011f, 1.07646f, 0.09052f, 0.45945f, 0.49915f, -0.73077f, 0.03013f, 0.35333f, -0.38455f, -0.48631f, 0.39345f, -0.78093f, 0.10064f, 0.27482f, 0.59083f, 0.53759f, -0.12699f, -0.69358f, 0.12825f, -0.25321f, -0.57579f, -0.06198f, -0.13142f, -0.36307f, -0.32010f, 0.09711f, 0.10643f, -0.71411f, 0.40166f, -0.09067f, 0.56115f, 0.15740f, -0.17864f, 0.15289f, -0.35388f, -0.83706f, 0.17701f, 0.19617f, -0.15744f, -0.19797f, -0.26185f, -0.66083f, 0.23647f, -0.44218f, 0.79299f, 0.08521f, 0.05147f, -0.08577f, -0.58118f, 1.06257f, -0.18821f, 0.00796f, 0.78104f, 0.48591f, -0.01992f, 0.17633f, 0.04394f, -0.20091f, 1.11132f, 0.16707f, 0.42896f, 0.09795f, -0.13338f, -0.32991f, -0.11065f, 0.80914f, -0.25293f, -0.21096f, 0.56481f, 0.14352f, -0.09473f, 0.32477f, -0.28283f, 0.01566f, 0.43171f, 0.41537f, -0.11588f, 0.38773f, -1.18996f, -1.00817f, 0.28860f, -0.49462f, -0.06964f, -0.19629f, -0.82487f, 0.07253f, -0.29669f, -0.64401f, 0.60417f, 0.01070f, 0.94541f, 0.43239f, 0.21133f, 0.00591f, -0.29982f, 0.37480f, -0.38770f, -0.28140f, -0.04815f, -0.25886f, 0.02449f, 0.42007f, -0.17300f, 0.46327f, -0.08097f, 0.27562f, -0.21540f, 0.30837f, -0.40159f, -0.44792f, 0.18093f, -0.00903f, -0.17932f, -0.35292f, -0.20673f, 0.17943f, -0.27597f, -0.12693f, -0.28070f, 0.27268f, -0.02863f, 0.13547f, 0.33808f, -0.36712f, 0.09200f, -0.06992f, -0.63867f, -0.06284f, 0.00132f, -0.11795f, -0.16589f, -0.61954f, -0.10119f, -0.05160f, -0.00540f, 0.12297f, 0.21002f, -0.22971f, 0.57022f, -0.11685f, -0.53266f, -0.00049f, -0.04726f, 0.77416f, 0.12220f, 0.25562f, -0.40881f, -0.01371f, 0.75067f, 0.25175f, 0.08301f, 0.70690f, 0.21221f, -0.55915f, -0.83717f, 0.11702f, 0.10210f, 0.34389f, 0.22604f, -0.40005f, -0.19583f, 0.56479f, 0.51176f, -0.47814f, 1.47284f, 0.30191f, -0.33869f, 0.17357f, -0.01001f, 0.15279f, 0.19277f, -0.04594f, -0.15084f, 0.01358f, 0.25717f, 0.33107f, 0.00968f, 0.13721f, -0.38153f, -0.38009f, 0.00093f, 0.33575f, -0.42329f, 0.54888f, -0.03390f, -0.11351f, 0.07723f, -0.06491f, -0.55491f, -0.12062f, 0.18216f, 0.05889f, -0.47591f, -0.17243f, 0.25544f, 0.13458f, 0.30870f, -0.02322f, 0.40457f, -0.39834f, -0.52731f, -0.17458f, 0.37871f, -0.00748f, 0.33070f, -0.06304f, 0.09470f, -0.39003f, -0.35301f, 0.02736f, 0.14428f, -0.14391f, -0.16590f, -0.59658f, -0.37852f, 0.09324f, -0.29500f, -0.41424f, 0.19464f, -0.40124f, -0.28571f, 0.48676f, -0.13026f, -0.39371f, -0.10248f, -0.18670f, -0.76950f, -0.48831f, 0.35000f, 0.10470f, 0.39055f, -0.12161f, 0.14602f, -0.77187f, -0.02255f, -0.16928f, -0.05340f, -0.71316f, -0.01977f, -0.32958f, -0.06051f, -0.25205f, 0.11794f, -0.14415f, -0.29835f, -0.38714f, -0.39033f, -0.01757f, 0.28625f, 0.00971f, -0.25124f, -0.17554f, 0.70093f, -0.09191f, -0.17234f, -0.55775f, -0.19349f, -0.17989f, 0.12208f, -0.06496f, 0.58728f, -0.58714f, 0.12221f, 0.46973f, 0.06862f, -0.26987f, 0.56683f, 0.01975f, 0.04977f, 0.48489f, 0.12717f, 1.14886f, 0.07534f, -0.02065f, -0.40830f, -0.01507f, 0.16354f, 0.82018f, 0.28214f)
    private val CIN_B2 = floatArrayOf(0.03276f, -0.08907f, -0.13591f, 0.08195f, -0.12373f, 0.04145f, 0.47664f, -0.12629f, -0.05573f, -0.10001f, 0.11586f, -0.04665f, -0.14192f, -0.03387f, -0.04781f, -0.11069f)
    private val CIN_W3 = floatArrayOf(-0.25216f, 0.14142f, -0.26189f, -0.05339f, 1.16113f, 0.01184f, 0.10641f, -0.18572f, -0.27869f, 0.32291f, -0.20435f, 0.11720f, -0.16840f, 0.14812f, -0.69412f, -0.73769f, 0.32126f, 0.43452f, -0.39391f, -0.48609f, -0.41975f, -0.32869f, -0.12902f, 0.23489f, -0.54769f, 0.01389f, 0.36181f, -0.22771f, -0.16728f, -0.20461f, 0.33535f, -0.27136f, 0.47172f, -0.02918f, -0.22824f, -0.33056f, -0.03941f, -0.32077f, 0.25144f, 0.29424f, 0.01161f, -0.85414f, -0.55337f, 0.31829f, -0.31640f, 0.22643f, -0.73606f, -0.25986f)
    private val CIN_B3 = floatArrayOf(-0.01713f, 0.12084f, 0.20900f)

    private val VIB_W1 = floatArrayOf(0.19727f, -0.50191f, 0.84319f, -1.15355f, -0.07412f, -0.39107f, -0.47211f, -0.13708f, -3.96645f, -0.36523f, -0.66043f, 0.13020f, -0.09880f, 0.36550f, 0.14017f, 0.04543f, 0.05444f, 0.66456f, 0.01614f, 0.74640f, 0.97013f, 0.53135f, -0.37218f, -0.71490f, -0.24332f, -1.78684f, -0.71070f, 0.03110f, -0.11298f, 0.45241f, -1.50603f, 0.36741f, 0.17829f, -0.51593f, 0.63904f, 0.72055f, -0.75143f, 0.36641f, 0.28395f, 0.20346f, 0.07309f, 0.64930f, -0.03970f, -1.87357f, 1.24809f, 0.24807f, -0.85613f, -1.20746f, -0.68604f, 1.06737f, 0.25202f, -0.00428f, -0.87884f, 0.98110f, 0.93557f, 1.42344f, 0.01764f, -0.01576f, 0.62914f, -0.41854f, -0.05527f, 0.02503f, -0.08048f, -0.59709f, -2.35257f, 0.11238f, -0.36404f, -0.62629f, 0.63699f, 0.60844f, 0.97456f, -0.27107f, -0.19847f, -0.00374f, -0.01007f, 0.06328f, -0.04098f, 0.26461f, 0.16563f, 0.08608f, 0.12352f, 0.62038f, 0.15357f, -0.10215f, 0.01284f, 0.72170f, 0.25267f, 0.09375f, -0.05951f, -0.02362f, 0.47827f, 0.07666f, -0.11094f, 0.18537f, 0.01964f, 0.05083f, -0.79163f, 0.41528f, -0.17978f, 0.06243f, 0.03175f, 1.17422f, -1.50358f, -0.65044f, -0.12859f, -0.15284f, 0.99555f, 0.66976f, -0.00485f, 0.10918f, 0.66635f, -0.41477f, -0.07788f, 0.15784f, -0.19240f, 0.55062f, 0.43598f, 1.05010f, -0.17009f, 0.08339f, 0.02478f, -0.00127f, 0.01461f, -0.01314f, 0.88277f, -0.02144f, 1.03138f, -0.04413f, -0.03177f, -1.02605f, 0.10008f, -0.47287f, -0.00177f, 0.43489f, -0.67912f, -0.03864f, 0.00955f, -0.85459f, 0.75816f, -0.01987f, 0.34287f, 0.43411f, 0.01161f, -0.00486f)
    private val VIB_B1 = floatArrayOf(0.50362f, 0.40521f, 0.24748f, 1.00202f, 1.00402f, -0.72267f, -0.23146f, -0.45327f, 0.23110f, 0.57111f, 0.35851f, 0.15717f, 0.69317f, -0.40985f, 0.57661f, 0.96540f, 0.11880f, -0.10825f, 0.04258f, 0.57171f, -0.06192f, 0.03223f, 0.45365f, 0.62512f)
    private val VIB_W2 = floatArrayOf(-0.19896f, -0.15617f, -0.36901f, -0.20140f, 0.36210f, -0.10225f, 0.20711f, -0.05211f, 0.17216f, 0.02987f, -0.43661f, -0.10086f, -0.17043f, 0.12737f, -0.01747f, 0.04613f, -0.24274f, 0.26456f, -1.07711f, -0.17597f, -0.99288f, 0.00866f, -0.16858f, 0.18364f, 0.27603f, 0.12806f, -0.43163f, -0.56515f, -0.06491f, -0.09778f, -0.13128f, -0.49005f, -0.49248f, 0.39707f, 0.16163f, -0.29892f, -0.33697f, 0.32826f, -0.12879f, -0.48378f, 0.38957f, -0.15960f, -0.18215f, 0.07425f, 0.03747f, -0.07753f, 0.06898f, 0.08153f, -0.22806f, -0.96963f, 0.24789f, -0.34769f, 0.53001f, 1.59946f, 0.07252f, 0.08579f, 0.49118f, -0.19458f, 0.33006f, 0.78076f, 0.60447f, -0.39601f, 0.07166f, 0.86638f, -0.21343f, -0.25978f, 0.51481f, 0.06012f, -0.03449f, 0.38090f, 0.37027f, -0.19525f, -0.07145f, -0.34963f, 0.18932f, 0.15778f, 0.49265f, 0.01606f, -0.01087f, -0.25878f, 0.16751f, 0.16410f, -0.55806f, 0.02060f, -0.25598f, -0.61082f, -0.36216f, -0.10747f, -0.57894f, -0.15907f, -0.25034f, 0.16343f, -0.52104f, 0.23592f, 0.14152f, 0.25398f, 0.42399f, 0.17307f, -0.06224f, -0.19157f, -0.18922f, -0.14809f, -0.73335f, 0.03550f, 0.45342f, 0.21899f, -0.07587f, 0.25626f, -0.20133f, -0.24216f, 0.05519f, -0.03770f, -0.65663f, 0.12500f, -0.74939f, 0.54737f, 0.09700f, -0.90407f, 0.23034f, -0.30624f, 0.13909f, 0.14892f, -0.67098f, -0.21048f, -1.15450f, 0.39579f, -0.68713f, 0.63648f, 0.17813f, -1.60527f, 0.13743f, 0.22392f, -0.47070f, -1.04684f, 0.06591f, 0.01072f, -0.10447f, 0.04916f, -0.49974f, -2.53385f, 0.15820f, -0.35550f, 0.37142f, -0.87782f, 0.31642f, -0.10284f, 0.27176f, -0.41971f, -0.08706f, 0.19150f, -0.43370f, 0.05772f, 0.55933f, -0.30864f, -0.02900f, 0.11510f, 0.02386f, 0.28592f, 0.21739f, 0.22401f, -0.55569f, 0.34497f, 0.52595f, -0.06390f, 0.16629f, -0.46991f, -0.18699f, 0.06539f, 0.13206f, 0.11632f, -0.41881f, 0.18634f, -0.08104f, 0.13798f, 0.18031f, -0.25575f, 0.39456f, -0.42427f, 0.39278f, -0.21447f, 0.25903f, 0.04823f, -0.39667f, -0.03776f, -0.33717f, -0.57449f, 0.13305f, -0.35243f, 0.25851f, 0.04252f, -0.39796f, 0.28382f, -0.10066f, 0.64715f, 0.26966f, -0.28103f, -1.59241f, 0.35817f, -0.32011f, 0.14585f, -0.20278f, 0.07854f, -0.55995f, -0.27107f, 0.21478f, 0.18445f, -0.38791f, 0.31899f, -0.27869f, -0.06357f, -0.27770f, -0.05029f, -0.15167f, 0.40265f, -0.52110f, 0.03394f, -0.21520f, 0.17395f, -0.17820f, -0.14700f, -0.06000f, 0.16966f, -0.13050f, 0.03060f, -0.36149f, -0.06775f, 0.42166f, 0.36646f, 0.34237f, 0.47277f, -0.39963f, -0.08915f, 0.00029f, -0.43318f, 0.41794f, 0.19107f, 0.26509f, -0.41667f, -0.34031f, -0.15956f, 0.16462f, 0.83728f, 0.79268f, 0.40854f, 0.25187f, 0.31477f, -0.46190f, 0.16881f, 0.03468f, 0.32684f, 0.32741f, 0.16301f, 0.95488f, 0.06525f, 0.25406f, 0.02676f, 0.25062f, -0.25857f, -0.02807f, -0.05810f, -0.59457f, 0.08340f, -0.00486f, -0.14001f, 0.69353f, 0.44924f, -1.66913f, -0.93376f, -1.02812f, -0.25008f, 0.45815f, -0.35948f, -0.07580f, -0.12956f, 0.26124f, -0.58989f, 0.01847f, 0.20273f, -0.03666f, -0.45665f, 0.46189f, 0.18375f, -0.23821f, -0.12563f, 0.15347f, -0.31217f, 0.34063f, 0.23568f, 0.08975f, -0.09065f, 0.31094f, 0.56724f, 0.02424f, 0.00118f, -0.13303f, 0.27980f, 0.22883f, 0.37118f, 0.11212f, 0.05263f, 0.18672f, -0.06061f, -0.58220f, -0.01036f, -0.25146f, -0.18321f, -0.42774f, -0.23831f, -0.87468f, 0.07411f, 0.01705f, -0.42186f, 0.65854f, -0.18399f, -0.12362f, -0.48592f, 0.20631f, 0.22226f, -0.26890f, -0.47587f, -0.59259f, -0.01898f, -0.06840f, -0.62899f, 0.39278f, 0.44407f, -0.60087f, -0.14841f, -0.43358f, -0.73910f, -0.13715f, -0.23914f, -0.08568f, -0.05728f, -0.53926f, 0.59032f, -0.10575f, -0.17857f, 0.24772f, -0.35832f, 0.61132f, -0.19662f, -0.38955f, -0.28484f, 0.67403f, 0.03636f, 0.16175f, -0.34888f, -0.00954f, -0.58694f, -0.13484f, 0.50354f, 0.02725f, -0.63298f, 0.33944f, 0.44837f, 0.17419f, -0.56044f, -0.57788f, -0.30511f, -0.13641f, -0.60824f, 0.89962f, 0.34464f, -0.88878f, -0.34232f, -0.19011f, 0.24581f, -0.29490f, 0.68621f, -0.05732f, 0.09495f, 0.20845f, -0.07731f, -0.00710f, -0.21866f, 0.21354f, 0.12307f, -0.63266f, -1.01483f, 0.18459f, 0.37335f, 0.20468f, -0.31785f)
    private val VIB_B2 = floatArrayOf(-0.15396f, 0.35767f, 0.28741f, -0.12441f, 0.50263f, 0.02522f, -0.21944f, 0.00000f, 0.05738f, -0.12040f, 0.34105f, 0.65110f, 0.78072f, -0.11538f, -0.08480f, -0.38884f)
    private val VIB_W3 = floatArrayOf(-0.74774f, 0.27479f, 0.38827f, 0.41219f, -0.07494f, -0.10586f, 0.25296f, -0.32706f, 0.44505f, 0.38435f, -0.18451f, 0.25701f, -0.02110f, 0.56103f, -0.02922f, -0.37156f, 0.00059f, 0.49713f, 0.59247f, 0.05114f, -0.21416f, 0.11391f, -0.45059f, 0.36335f, -0.13492f, 0.29348f, 0.01602f, 0.59587f, 0.36949f, -0.43792f, 0.02535f, 0.02600f, -0.38986f, -0.17318f, 0.04886f, -0.01207f, 0.00902f, -0.00684f, -0.83155f, 0.00424f, -0.07033f, 0.01956f, 0.13919f, 0.15399f, 0.42763f, -0.28000f, -0.50900f, -0.32657f)
    private val VIB_B3 = floatArrayOf(0.45219f, 0.19527f, 0.31752f)

    private val REAL_W1 = floatArrayOf(-1.42992f, -0.91934f, 0.59183f, 1.00287f, -0.50143f, 0.57854f, 0.53203f, -0.36496f, -0.16995f, 0.28954f, 1.22847f, -0.47896f, 0.38060f, 0.22574f, 0.57654f, 0.31455f, -0.29771f, 0.03166f, -0.34283f, -0.13303f, 0.51793f, 0.74302f, -0.04478f, -0.11175f, 0.30676f, -0.24141f, 0.12306f, -1.34361f, 0.35585f, 0.45213f, 0.32610f, 1.14689f, -0.34885f, -1.73843f, -0.31380f, 0.80254f, 0.05135f, -0.41314f, 0.31861f, 0.24265f, 0.20115f, -0.61053f, -0.69252f, 0.16873f, 0.08653f, -0.14094f, -0.77279f, 0.24069f, 0.49389f, 0.81520f, -0.28252f, -0.35094f, 0.73180f, -0.49064f, 0.53684f, -1.34254f, -0.41479f, 0.95098f, -0.31035f, 0.03300f, 0.79168f, 1.46201f, 0.59731f, 0.89101f, 0.92139f, 0.14789f, 0.34195f, -0.09180f, 0.45524f, -1.02634f, -0.07352f, 0.73679f, -0.01340f, 0.03781f, -0.19600f, 0.05218f, 0.01960f, 1.04140f, -0.09680f, 0.12773f, -0.48421f, 0.01027f, 0.06673f, -0.08331f, 0.19322f, 0.02007f, -0.78510f, 0.88827f, 0.04650f, 0.37534f, -1.50946f, 0.50152f, -0.43093f, 0.26431f, -0.05399f, -0.00276f, -0.02588f, -0.02846f, 0.03925f, -0.05756f, -1.08098f, 0.13386f, 0.30329f, 0.10933f, -0.06964f, 0.00540f, -0.45915f, 0.10289f, 0.00777f, -0.05541f, 0.03805f, -0.44373f, 0.63633f, -0.78241f, 0.05930f, 0.18659f, 0.34134f, 0.11164f, 0.01827f, -0.54518f, 0.11067f, -0.06678f, 0.27427f, 0.00155f, -0.00471f, 0.10121f, -0.00650f, -0.18924f, 0.09672f, 0.03698f, -0.04852f, 0.01375f, -0.22317f, -0.09589f, -0.07899f, 0.66801f, -0.24354f, 0.23148f, 0.21876f, -0.36588f, 0.26829f, -0.12152f, -0.24638f, 0.06018f)
    private val REAL_B1 = floatArrayOf(0.03994f, 0.14747f, -0.00881f, 0.19950f, 0.20974f, -0.32610f, -0.18548f, 0.09839f, 0.37244f, -0.05169f, 0.00269f, 0.12947f, -0.19438f, 0.17718f, -0.49200f, -0.06599f, -0.07910f, -0.08294f, 0.17448f, -0.13338f, -0.08115f, -0.04504f, -0.03988f, -0.28505f)
    private val REAL_W2 = floatArrayOf(-0.00489f, 0.26720f, -0.29349f, -0.02985f, 0.25352f, -0.27517f, 0.24507f, -0.08710f, -0.17709f, -0.26705f, -0.08814f, 0.42331f, -0.11136f, -0.71454f, -0.35879f, -0.89370f, -0.13420f, -0.01644f, 0.79135f, -0.61686f, 0.74234f, -0.85360f, 0.41280f, -0.38797f, 0.06528f, 0.00714f, 0.52617f, 0.89072f, 0.52091f, -0.55076f, -1.40998f, -1.38788f, -0.33682f, -0.07737f, -0.40323f, 0.06466f, 0.04571f, -0.53291f, -0.75670f, -0.45596f, 0.03315f, -0.13965f, 0.03863f, -0.48599f, -0.21125f, -0.38493f, 0.30759f, 0.00896f, -0.25463f, -0.61229f, 0.18314f, -0.72450f, 0.12045f, -0.24024f, 0.89252f, 0.06847f, -0.23008f, -0.77812f, 0.34242f, -0.65300f, 0.44029f, -0.67287f, -0.37604f, -0.45685f, -0.32988f, -0.29581f, 0.20736f, 0.63413f, 0.68081f, -0.08546f, -0.10918f, 0.10282f, -0.02142f, -0.04994f, 0.09351f, 0.13412f, 0.15847f, -0.01306f, -1.04333f, 0.19747f, 0.38839f, 0.10723f, 0.04073f, 0.16790f, 0.16884f, -0.09984f, 0.54475f, -0.49389f, -0.20418f, -0.06672f, -0.12992f, -0.14045f, -0.05635f, 0.57412f, -0.11239f, 0.43695f, -0.09163f, 0.29746f, 0.00712f, 0.44855f, -0.45547f, -0.08741f, -0.22376f, 0.28934f, -0.38309f, -0.15805f, -0.10643f, -0.14590f, -0.57967f, 0.05242f, 0.21890f, -0.14804f, -0.00295f, 0.11601f, -0.07302f, 0.52315f, 0.34526f, -0.02240f, -0.21386f, 0.05036f, -0.18477f, -0.05848f, 0.59360f, 0.24275f, -0.05120f, -0.53363f, -0.67254f, -0.20185f, -0.11229f, 0.31085f, 0.12499f, -0.26767f, -0.32639f, -0.11687f, 0.42204f, 0.05816f, 0.36664f, 0.21537f, 0.23313f, 0.01562f, -0.13097f, 1.07890f, -0.25789f, -0.76526f, 0.02781f, 0.25140f, -0.38846f, -0.89887f, -0.40733f, -0.64429f, -0.38645f, 0.12100f, -0.43539f, 0.05609f, -0.16440f, 0.23925f, 0.57983f, -1.25787f, -1.38437f, -1.37052f, -0.34920f, 0.16392f, 0.20594f, 0.31552f, 0.09569f, -0.27138f, -0.43000f, 0.29394f, 0.03807f, -0.09333f, 0.07941f, -0.37586f, -0.20379f, -0.16851f, -0.65302f, -0.24428f, 0.14333f, 0.24003f, 0.67700f, 0.38484f, 0.42288f, 0.05759f, 0.04660f, -0.01385f, -0.04410f, -0.02245f, 0.16621f, -0.32762f, 0.23441f, -0.47963f, 0.08811f, -0.33607f, 0.27185f, -0.03119f, -0.30976f, 0.04936f, -0.17607f, 0.06367f, 0.46254f, 0.26015f, -0.11988f, -0.04586f, 0.47293f, 0.09768f, -0.46588f, 0.32903f, 0.15311f, -0.12883f, -0.23528f, 0.01703f, -0.68006f, -0.25232f, -0.77401f, 0.64660f, -0.09737f, -0.77764f, -0.00411f, 0.02456f, -0.01513f, 0.40530f, 0.16643f, 0.24544f, 0.28048f, 0.27669f, -0.20462f, 0.17801f, 0.05066f, -0.09221f, 0.00061f, -0.16898f, -0.02010f, -0.02847f, -0.00451f, -0.18192f, -0.20074f, -0.53820f, -0.18319f, -0.95673f, -0.17454f, 0.36129f, -0.27844f, 0.49261f, 0.06430f, -0.22277f, -0.12836f, 0.19370f, -0.29148f, -0.05274f, -0.59888f, -0.02226f, -0.41749f, 0.11722f, -0.04232f, 0.06970f, 0.06748f, -0.18480f, -0.68927f, 0.01100f, 0.16942f, -0.26356f, -0.05244f, 0.30659f, -0.41398f, 0.06308f, -0.21820f, -0.07187f, -0.01802f, 0.16164f, 0.06979f, -0.17972f, 0.47843f, 0.02130f, 0.53510f, 0.09016f, -0.09328f, 0.21681f, -0.10778f, -0.01445f, 0.22343f, 0.11394f, 0.58617f, 0.07117f, 0.02230f, 0.19787f, 0.05980f, 0.14448f, -0.39194f, -0.10256f, 0.14749f, -0.14041f, -0.13562f, 0.00541f, -0.06602f, 0.14744f, -0.04704f, -0.32386f, -0.49615f, -0.17542f, -0.21440f, 0.08629f, 0.06773f, -0.30789f, 0.09386f, 0.53140f, -0.33084f, 0.16005f, -0.13299f, 0.18891f, -0.02747f, 0.23250f, 0.20306f, -0.19186f, 0.39993f, 0.02938f, 0.10601f, 0.01159f, 0.15490f, -0.04175f, 0.37257f, -0.01588f, 0.11981f, 0.40059f, 0.37832f, -0.08027f, 0.32176f, 0.06628f, 0.30708f, -0.17679f, 0.38311f, -0.00214f, -0.24120f, 0.48335f, 0.17835f, 0.12871f, -0.08237f, 0.17896f, -0.08409f, -0.22248f, 0.43997f, 0.03714f, 0.42505f, -0.33734f, -0.44272f, -0.44096f, 0.04821f, 0.33809f, -0.01726f, -0.06078f, 0.29244f, -0.91483f, -0.23350f, 0.30921f, 0.19318f, 0.03116f, -0.17653f, -0.13872f, 0.02581f, -0.13855f, -0.36733f, -0.00246f, -0.16311f, 0.07287f, -0.05550f, -0.20169f, 0.11134f, -0.06870f, 0.46873f, 0.12593f, -0.21478f, -0.27458f, -0.01888f, 0.52654f, -0.14283f, 0.51886f, -0.14237f, -0.03585f, -0.27442f, 0.03372f, -0.65155f, 0.00944f, -0.41837f, -0.14077f, -0.12662f, 0.12543f)
    private val REAL_B2 = floatArrayOf(-0.09129f, -0.03628f, -0.10958f, -0.08876f, -0.00894f, -0.16646f, 0.03195f, -0.05289f, -0.09959f, -0.05607f, -0.02818f, -0.07329f, 0.58784f, -0.10170f, -0.05521f, -0.16354f)
    private val REAL_W3 = floatArrayOf(-0.01231f, -0.06382f, -0.03514f, -0.00723f, -0.00160f, -0.01053f, -0.05642f, 0.10062f, 0.05032f, -0.05554f, 0.09175f, -0.06898f, 0.08154f, -0.10832f, 0.08227f, -0.09764f, 0.01288f, 0.13582f, 0.06483f, 0.03328f, 0.06319f, 0.02450f, -0.00466f, -0.00707f, 0.06704f, 0.02570f, 0.00858f, -0.05972f, -0.00866f, 0.06471f, 0.03052f, -0.01959f, 0.01118f, 0.05629f, -0.00270f, -0.03740f, -0.15808f, 0.02465f, -0.03511f, -0.19127f, 0.00153f, 0.20435f, 0.08576f, -0.20690f, 0.06814f, 0.23428f, -0.01157f, -0.28119f)
    private val REAL_B3 = floatArrayOf(0.08749f, -0.03337f, -0.00117f)

    private val TANH_LUT = FloatArray(513) { i ->
        val x = -6.0 + i * (12.0 / 512.0)
        tanh(x).toFloat()
    }

    private const val LUT_STRIDE_R = 17 * 17 * 3
    private const val LUT_STRIDE_G = 17 * 3
    private val IDX_R = IntArray(256) { v -> ((v * (16f / 255f)).toInt().coerceIn(0, 15)) * LUT_STRIDE_R }
    private val IDX_G = IntArray(256) { v -> ((v * (16f / 255f)).toInt().coerceIn(0, 15)) * LUT_STRIDE_G }
    private val IDX_B = IntArray(256) { v -> ((v * (16f / 255f)).toInt().coerceIn(0, 15)) * 3 }
    private val FRAC = FloatArray(256) { v ->
        val f = v * (16f / 255f)
        f - f.toInt().coerceIn(0, 15)
    }

    private fun fastTanh(x: Float): Float =
        TANH_LUT[((x + 6f) * (512f / 12f) + 0.5f).toInt().coerceIn(0, 512)]

    private fun ss(e0: Float, e1: Float, x: Float): Float {
        var t = (x - e0) / (e1 - e0)
        if (t < 0f) t = 0f else if (t > 1f) t = 1f
        return t * t * (3f - 2f * t)
    }

    /** Thông số môi trường ánh sáng & màu sắc của ảnh (đo thưa < 0,5 ms). */
    data class SceneStats(
        val p05: Float,
        val p50: Float,
        val p95: Float,
        val darkFrac: Float,
        val brightFrac: Float,
        val warmNorm: Float,
        val tintNorm: Float,
        val isoNorm: Float,
        val protectSkin: Float,
        val p99: Float = p95,
        val hotFrac: Float = brightFrac
    )

    /** Đo thống kê môi trường ánh sáng trực tiếp từ mảng pixel đầy đủ (< 0,4 ms). */
    fun analyzeScene(px: IntArray, w: Int, h: Int, iso: Int): SceneStats {
        val hist = IntArray(256)
        var skinCnt = 0
        var midCnt = 0
        var sumWarm = 0.0
        var sumTint = 0.0
        var darkCnt = 0
        var brightCnt = 0
        var hotCnt = 0
        var tot = 0
        val stepY = max(1, h / 96)
        val stepX = max(1, w / 96)
        var sy = 0
        while (sy < h) {
            val ro = sy * w
            var sx = 0
            while (sx < w) {
                val p = px[ro + sx]
                val r = (p shr 16) and 255
                val g = (p shr 8) and 255
                val b = p and 255
                val yv = 0.299f * r + 0.587f * g + 0.114f * b
                val yi = yv.toInt().coerceIn(0, 255)
                hist[yi]++
                if (yi < 56) darkCnt++
                if (yi > 232) brightCnt++
                if (yi > 212 || max(r, max(g, b)) > 238) hotCnt++
                val cb = b - yv
                val cr = r - yv
                if (yi in 48..225 && cb in -30f..-4f && cr in 8f..36f && r > g && g > b - 10) skinCnt++
                if (yi in 28..224) {
                    val cmax = max(r, max(g, b))
                    val cmin = min(r, min(g, b))
                    // Ưu tiên vùng gần trung tính để ước lượng ánh sáng đèn (WB) chính xác, tránh lệch bởi vật thể rực màu
                    if (cmax - cmin < 85) {
                        sumWarm += (r - b)
                        sumTint += (g - 0.5 * (r + b))
                        midCnt++
                    }
                }
                tot++
                sx += stepX
            }
            sy += stepY
        }
        return finalizeStats(hist, tot, darkCnt, brightCnt, hotCnt, skinCnt, midCnt, sumWarm, sumTint, iso)
    }

    /** Đo thống kê môi trường ánh sáng trực tiếp từ Bitmap theo từng dòng mẫu (~32 KB RAM, an toàn cho ảnh 50–100 MP). */
    fun analyzeBitmap(src: Bitmap, iso: Int): SceneStats {
        val w = src.width
        val h = src.height
        val hist = IntArray(256)
        var skinCnt = 0
        var midCnt = 0
        var sumWarm = 0.0
        var sumTint = 0.0
        var darkCnt = 0
        var brightCnt = 0
        var hotCnt = 0
        var tot = 0
        val stepY = max(1, h / 72)
        val stepX = max(1, w / 96)
        val row = IntArray(w)
        var sy = 0
        while (sy < h) {
            src.getPixels(row, 0, w, 0, sy, w, 1)
            var sx = 0
            while (sx < w) {
                val p = row[sx]
                val r = (p shr 16) and 255
                val g = (p shr 8) and 255
                val b = p and 255
                val yv = 0.299f * r + 0.587f * g + 0.114f * b
                val yi = yv.toInt().coerceIn(0, 255)
                hist[yi]++
                if (yi < 56) darkCnt++
                if (yi > 232) brightCnt++
                if (yi > 212 || max(r, max(g, b)) > 238) hotCnt++
                val cb = b - yv
                val cr = r - yv
                if (yi in 48..225 && cb in -30f..-4f && cr in 8f..36f && r > g && g > b - 10) skinCnt++
                if (yi in 28..224) {
                    val cmax = max(r, max(g, b))
                    val cmin = min(r, min(g, b))
                    if (cmax - cmin < 85) {
                        sumWarm += (r - b)
                        sumTint += (g - 0.5 * (r + b))
                        midCnt++
                    }
                }
                tot++
                sx += stepX
            }
            sy += stepY
        }
        return finalizeStats(hist, tot, darkCnt, brightCnt, hotCnt, skinCnt, midCnt, sumWarm, sumTint, iso)
    }

    private fun finalizeStats(
        hist: IntArray, tot: Int, darkCnt: Int, brightCnt: Int, hotCnt: Int,
        skinCnt: Int, midCnt: Int, sumWarm: Double, sumTint: Double, iso: Int
    ): SceneStats {
        val n = max(1, tot)
        fun pct(q: Float): Float {
            val tgt = (n * q).toInt()
            var acc = 0
            for (i in 0 until 256) {
                acc += hist[i]
                if (acc >= tgt) return i / 255f
            }
            return 1f
        }
        val p05 = pct(0.05f)
        val p50 = pct(0.50f)
        val p95 = pct(0.95f)
        val p99 = pct(0.99f)
        val darkFrac = darkCnt.toFloat() / n
        val brightFrac = brightCnt.toFloat() / n
        val hotFrac = hotCnt.toFloat() / n
        val protectSkin = if (skinCnt.toFloat() / n >= 0.09f) 1f else 0f
        val warmMean = if (midCnt >= 16) (sumWarm / midCnt).toFloat() else 0f
        val tintMean = if (midCnt >= 16) (sumTint / midCnt).toFloat() else 0f
        val warmNorm = (warmMean / 58f).coerceIn(-0.65f, 0.85f)
        val tintNorm = (tintMean / 42f).coerceIn(-0.55f, 0.55f)
        val isoNorm = (ln(max(50f, iso.toFloat()) / 100f) / (ln(2f) * 6f)).coerceIn(0f, 1f)
        return SceneStats(p05, p50, p95, darkFrac, brightFrac, warmNorm, tintNorm, isoNorm, protectSkin, p99, hotFrac)
    }

    /** Tính sẵn bảng bình phương khoảng cách hướng tâm cho tối viền quang học (< 0,05 ms). */
    fun buildVignetteAxis(n: Int): FloatArray {
        val c = (n - 1) * 0.5f
        val invC = if (c > 1f) 1f / c else 1f
        return FloatArray(n) { i ->
            val d = (i - c) * invC
            d * d
        }
    }

    /** Hệ số tối viền quang học điện ảnh: giữ sáng sâu ở tâm, tối dịu 12–24% ra viền và góc. */
    fun vignetteGain(r2: Float, strength: Float = 1f): Float =
        1f - (0.24f * strength.coerceIn(0f, 1.15f)) * ss(0.32f, 1.85f, r2)

    /**
     * Sinh bảng màu 3D-LUT 17×17×17 kết hợp:
     * 1) Cân bằng phơi sáng thích ứng môi trường (tránh cháy sáng vùng sáng mạnh & nâng sáng dịu khi ảnh quá tối, giữ nền đen sâu).
     * 2) Suy luận mạng nơ-ron 6→24→16→3 theo chế độ AI Color (Hassle Cinema / Vibrant / Real Color).
     */
    fun buildAdaptiveLut3D(mode: Int, stats: SceneStats): FloatArray {
        val n = 17
        val lut = FloatArray(n * n * n * 3)
        val inv = 1f / (n - 1)

        val w1: FloatArray
        val b1: FloatArray
        val w2: FloatArray
        val b2: FloatArray
        val w3: FloatArray
        val b3: FloatArray
        val c0: Float
        val c1: Float
        val c2: Float
        when (mode) {
            MODE_VIBRANT -> {
                w1 = VIB_W1; b1 = VIB_B1; w2 = VIB_W2; b2 = VIB_B2; w3 = VIB_W3; b3 = VIB_B3
                c0 = stats.warmNorm.coerceIn(-0.4f, 0.8f)
                c1 = stats.isoNorm
                c2 = stats.protectSkin
            }
            MODE_REAL -> {
                w1 = REAL_W1; b1 = REAL_B1; w2 = REAL_W2; b2 = REAL_B2; w3 = REAL_W3; b3 = REAL_B3
                c0 = stats.warmNorm
                c1 = stats.tintNorm
                c2 = stats.isoNorm
            }
            else -> {
                w1 = CIN_W1; b1 = CIN_B1; w2 = CIN_W2; b2 = CIN_B2; w3 = CIN_W3; b3 = CIN_B3
                c0 = stats.warmNorm.coerceIn(-0.3f, 0.8f)
                c1 = stats.isoNorm
                c2 = stats.protectSkin
            }
        }

        // Tham số điều chỉnh phơi sáng thích ứng theo môi trường ánh sáng (nhúng sẵn vào 3D-LUT, 0 ms thêm trên pixel)
        // Phát hiện CẢ vùng sáng toàn khung (p95/brightFrac) LẪN đốm đèn rọi cục bộ trên mặt trong phòng tối (p99/hotFrac)
        val hiTrim = if (mode == MODE_VIBRANT) {
            val globalHi = ((stats.p95 - 0.86f).coerceAtLeast(0f) * 1.05f + (stats.brightFrac - 0.025f).coerceAtLeast(0f) * 0.90f)
            val localHi = ((stats.p99 - 0.84f).coerceAtLeast(0f) * 0.90f + (stats.hotFrac - 0.016f).coerceAtLeast(0f) * 0.75f)
            max(globalHi, localHi).coerceIn(0f, 0.24f)
        } else {
            val globalHi = ((stats.p95 - 0.76f).coerceAtLeast(0f) * 1.45f + (stats.brightFrac - 0.010f).coerceAtLeast(0f) * 1.65f)
            val localHi = ((stats.p99 - 0.76f).coerceAtLeast(0f) * 1.25f + (stats.hotFrac - 0.008f).coerceAtLeast(0f) * 1.15f)
            max(globalHi, localHi).coerceIn(0f, 0.44f)
        }
        val overPull = if (mode == MODE_VIBRANT) {
            0f
        } else if (stats.p50 > 0.56f) {
            ((stats.p50 - 0.56f) * 0.58f).coerceIn(0f, 0.18f)
        } else 0f
        // Hassle Cinema: giữ nguyên độ sâu deep dark & bụi bặm (chỉ cứu tối nhẹ khi toàn khung cực tối p50 < 0.12 & p95 < 0.42)
        // Vibrant: KHÔNG nâng vùng tối (darkLift = 0) để giữ nền đen trong sâu, dứt điểm cảm giác bệt/mờ sương
        // Real Color: chỉ nâng sáng dịu khi toàn cảnh thực sự thiếu sáng (p50 < 0.24 & p95 < 0.68)
        val darkLift = when (mode) {
            MODE_CINEMA -> if (stats.p50 < 0.12f && stats.p95 < 0.42f) {
                ((0.12f - stats.p50) * 0.65f).coerceIn(0f, 0.07f) * (1f - 0.35f * stats.isoNorm)
            } else 0f
            MODE_VIBRANT -> 0f
            else -> if (stats.p50 < 0.24f && stats.p95 < 0.68f) {
                val rawLift = ((0.24f - stats.p50) * 0.62f).coerceIn(0f, 0.13f)
                rawLift * (1f - 0.50f * ss(0.55f, 0.70f, stats.p95)) * (1f - 0.30f * stats.isoNorm)
            } else 0f
        }

        // Tính trước phần bias cố định theo cảnh (c0, c1, c2) một lần duy nhất thay vì lặp 4.913 lần
        val b1c = FloatArray(24) { j ->
            c0 * w1[72 + j] + c1 * w1[96 + j] + c2 * w1[120 + j] + b1[j]
        }
        IntStream.range(0, n).parallel().forEach { ri ->
            val h1 = FloatArray(24)
            val h2 = FloatArray(16)
            val r0 = ri * inv
            var ptr = ri * n * n * 3
            for (gi in 0 until n) {
                val g0 = gi * inv
                for (bi in 0 until n) {
                    val b0 = bi * inv

                    // Bước 1: Điều chỉnh phơi sáng thông minh theo môi trường ánh sáng
                    val y0 = 0.299f * r0 + 0.587f * g0 + 0.114f * b0
                    var yAdj = y0
                    if (darkLift > 0.002f && y0 > 0.004f) {
                        val liftMask = ss(0.015f, 0.20f, y0) * (1f - ss(0.48f, 0.86f, y0))
                        yAdj += darkLift * liftMask * (0.28f + 0.72f * (1f - y0))
                    }
                    if (overPull > 0.002f && y0 > 0.05f) {
                        yAdj *= (1f - overPull * ss(0.06f, 0.55f, y0))
                    }
                    val cMax0 = max(r0, max(g0, b0))
                    val hiDrive = max(y0, cMax0 * 0.92f)
                    if (hiTrim > 0.002f && hiDrive > 0.58f) {
                        val hiMask = ss(0.58f, 0.95f, hiDrive)
                        yAdj -= hiTrim * hiMask * (hiDrive - 0.54f)
                    }
                    yAdj = yAdj.coerceIn(0f, 1f)
                    val expScale = if (y0 > 0.002f) (yAdj / y0).coerceIn(0.64f, 1.48f) else 1f
                    var r = (r0 * expScale).coerceIn(0f, 1f)
                    var g = (g0 * expScale).coerceIn(0f, 1f)
                    var b = (b0 * expScale).coerceIn(0f, 1f)
                    if (hiTrim > 0.02f && hiDrive > 0.78f) {
                        val desatK = if (mode == MODE_VIBRANT) 0.09f else 0.24f
                        val desat = desatK * hiTrim * ss(0.78f, 0.98f, hiDrive)
                        val ym = 0.299f * r + 0.587f * g + 0.114f * b
                        r += (ym - r) * desat
                        g += (ym - g) * desat
                        b += (ym - b) * desat
                    }

                    // Bước 2: Suy luận mạng nơ-ron LUNA.4I AI Color (6→24→16→3) bỏ qua các nút ReLU = 0
                    for (j in 0 until 24) {
                        val z = r * w1[j] + g * w1[24 + j] + b * w1[48 + j] + b1c[j]
                        h1[j] = if (z > 0f) z else 0f
                    }
                    for (j in 0 until 16) h2[j] = b2[j]
                    for (k in 0 until 24) {
                        val hk = h1[k]
                        if (hk != 0f) {
                            val off = k * 16
                            for (j in 0 until 16) h2[j] += hk * w2[off + j]
                        }
                    }
                    var z0 = b3[0]; var z1 = b3[1]; var z2 = b3[2]
                    for (k in 0 until 16) {
                        val hk = h2[k]
                        if (hk > 0f) {
                            val off = k * 3
                            z0 += hk * w3[off]
                            z1 += hk * w3[off + 1]
                            z2 += hk * w3[off + 2]
                        }
                    }
                    var ro = (r + fastTanh(z0) * 0.25f).coerceIn(0f, 1f)
                    var go = (g + fastTanh(z1) * 0.25f).coerceIn(0f, 1f)
                    var bo = (b + fastTanh(z2) * 0.25f).coerceIn(0f, 1f)
                    if (mode == MODE_VIBRANT) {
                        // Vibrant thế hệ mới: rực rỡ rõ nét, trong trẻo, khối tương phản chắc (không bệt/nhợt nhạt),
                        // giữ nền đen sâu sạch và bảo vệ tông da tự nhiên không bị cháy cam.
                        val yl = 0.299f * ro + 0.587f * go + 0.114f * bo
                        val cmax = max(ro, max(go, bo))
                        val cmin = min(ro, min(go, bo))
                        val satV = (cmax - cmin) / max(cmax, 0.001f)
                        val chromaMask = ss(0.020f, 0.085f, satV)
                        val cb = bo - yl
                        val cr = ro - yl
                        val skin = if (ro > go && go > bo - 0.03f) {
                            ss(0.18f, 0.34f, yl) * (1f - ss(0.84f, 0.96f, yl)) *
                                ss(-0.26f, -0.11f, cb) * (1f - ss(0.00f, 0.08f, cb)) *
                                ss(0.03f, 0.08f, cr) * (1f - ss(0.17f, 0.27f, cr))
                        } else 0f
                        val isoAtten = 1f - 0.14f * stats.isoNorm
                        val midToneW = 0.72f + 0.28f * ss(0.08f, 0.28f, yl) * (1f - ss(0.82f, 0.98f, yl))
                        val vibBoost = (0.46f + 0.42f * (1f - satV) * (1f - satV)) * isoAtten * chromaMask * midToneW
                        val skinCap = (if (stats.protectSkin > 0.5f) 0.08f else 0.13f) * isoAtten * chromaMask
                        val satGain = 1f + vibBoost * (1f - skin) + skinCap * skin

                        // Đường cong tương phản S-curve sắc nét + neo điểm đen trong trẻo để khử hoàn toàn cảm giác mờ sương
                        val sCurve = yl * yl * (3f - 2f * yl)
                        val dehazeDip = 0.024f * ss(0.02f, 0.16f, yl) * (1f - ss(0.18f, 0.44f, yl))
                        val yTarget = (yl + (sCurve - yl) * 0.36f - dehazeDip).coerceIn(0f, 1f)
                        val lumaScale = if (yl > 0.002f) (yTarget / yl).coerceIn(0.76f, 1.24f) else 1f

                        ro = ((yl + (ro - yl) * satGain) * lumaScale).coerceIn(0f, 1f)
                        go = ((yl + (go - yl) * satGain) * lumaScale).coerceIn(0f, 1f)
                        bo = ((yl + (bo - yl) * satGain) * lumaScale).coerceIn(0f, 1f)
                    }
                    // Bước 3: Vai nén mềm Filmic Highlight Shoulder hậu mạng nơ-ron (ngăn cắt cứng kênh R=255 trên da dưới đèn rọi)
                    val outMax = max(ro, max(go, bo))
                    val knee = if (mode == MODE_VIBRANT) 0.86f else 0.80f
                    if (outMax > knee) {
                        val span = 1f - knee
                        val u = ((outMax - knee) / span).coerceIn(0f, 1f)
                        val kRoll = (if (mode == MODE_VIBRANT) 0.55f else 0.95f) + hiTrim * 1.10f + stats.protectSkin * 0.25f
                        // Nén mềm bảo toàn độ chuyển khối tới đỉnh ~0.985 thay vì đập phẳng trắng bệch
                        val comp = u / (1f + kRoll * u * u)
                        val ceiling = 1f / (1f + kRoll * 0.62f)
                        val targetMax = (knee + span * (comp / ceiling).coerceAtMost(1f)).coerceAtMost(0.992f)
                        val sc = targetMax / outMax
                        ro *= sc
                        go *= sc
                        bo *= sc
                        // Giảm bão hòa vi mô ở đỉnh sáng > 0.86 giống phim nhựa để chuyển tông da ấm mượt, không viền gắt
                        if (outMax > 0.86f) {
                            val rollDesat = (if (mode == MODE_VIBRANT) 0.10f else 0.20f) * ss(0.86f, 1.0f, outMax)
                            val yOut = 0.299f * ro + 0.587f * go + 0.114f * bo
                            ro += (yOut - ro) * rollDesat
                            go += (yOut - go) * rollDesat
                            bo += (yOut - bo) * rollDesat
                        }
                    }
                    lut[ptr++] = ro.coerceIn(0f, 1f) * 255f
                    lut[ptr++] = go.coerceIn(0f, 1f) * 255f
                    lut[ptr++] = bo.coerceIn(0f, 1f) * 255f
                }
            }
        }
        return lut
    }

    /**
     * Áp trực tiếp bộ lọc LUNA.4I - AI Color (kèm phơi sáng thích ứng môi trường) theo từng dải đa luồng không khóa.
     * - An toàn bộ nhớ cho cả ảnh 50 MP (HQ) & 100 MP (UP), ghi trực tiếp tại chỗ nếu Bitmap mutable.
     * - Khi `fastChromaDenoise = true` (Chế độ chụp nhanh): khử nhanh nhiễu màu 1/4 + phủ màu AI trong 1 lượt (~28 ms).
     */
    fun applyColorMode(
        src: Bitmap,
        iso: Int,
        mode: Int,
        amount: Float = 1f,
        fastChromaDenoise: Boolean = false
    ): Bitmap? {
        if (mode == MODE_NONE || amount <= 0.001f) return null
        val w = src.width
        val h = src.height
        if (w < 32 || h < 32) return null
        return try {
            val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, MultiFrame.coreCap)
            val amt = amount.coerceIn(0f, 1.5f)
            val doBlend = abs(amt - 1f) > 0.01f
            val stats = analyzeBitmap(src, iso)
            val lut3d = buildAdaptiveLut3D(mode, stats)
            val useVig = mode == MODE_CINEMA
            val vx = if (useVig) buildVignetteAxis(w) else null
            val vy = if (useVig) buildVignetteAxis(h) else null
            val vigStr = amt.coerceAtMost(1.1f)
            val lutStrideR = 17 * 17 * 3
            val lutStrideG = 17 * 3

            val out = if (src.isMutable) src else Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

            if (fastChromaDenoise && w.toLong() * h <= 20_000_000L) {
                // Đường siêu nhanh cho Fast Mode: khử nhiễu màu 1/4 (~8 ms) + phủ 3D-LUT AI trong 1 lượt (~28 ms tổng)
                val px = IntArray(w * h)
                src.getPixels(px, 0, w, 0, 0, w, h)
                val cw = (w + 3) shr 2
                val ch = (h + 3) shr 2
                val cCb = FloatArray(cw * ch)
                val cCr = FloatArray(cw * ch)
                val tCb = FloatArray(cw * ch)
                val tCr = FloatArray(cw * ch)
                val isoT = ((iso - 80f) / 900f).coerceIn(0f, 1f)
                val chStr = (0.45f + 0.35f * isoT).coerceAtMost(0.82f)
                IntStream.range(0, cores).parallel().forEach { tid ->
                    val cy0 = (ch * tid) / cores
                    val cy1 = (ch * (tid + 1)) / cores
                    for (cy in cy0 until cy1) {
                        val y0 = cy shl 2
                        val y1 = min(h, y0 + 4)
                        val cro = cy * cw
                        for (cx in 0 until cw) {
                            val x0 = cx shl 2
                            val x1 = min(w, x0 + 4)
                            var sb = 0f; var sr = 0f; var cnt = 0
                            for (yy in y0 until y1) {
                                val ro = yy * w
                                for (xx in x0 until x1) {
                                    val p = px[ro + xx]
                                    val r = (p shr 16) and 255
                                    val g = (p shr 8) and 255
                                    val b = p and 255
                                    val yv = (299 * r + 587 * g + 114 * b) * 0.001f
                                    sb += (b - yv); sr += (r - yv); cnt++
                                }
                            }
                            val invC = if (cnt > 0) 1f / cnt else 0f
                            cCb[cro + cx] = sb * invC
                            cCr[cro + cx] = sr * invC
                        }
                    }
                }
                for (cy in 0 until ch) {
                    val ro = cy * cw
                    for (cx in 0 until cw) {
                        val xl = max(0, cx - 1); val xr = min(cw - 1, cx + 1)
                        tCb[ro + cx] = (cCb[ro + xl] + 2f * cCb[ro + cx] + cCb[ro + xr]) * 0.25f
                        tCr[ro + cx] = (cCr[ro + xl] + 2f * cCr[ro + cx] + cCr[ro + xr]) * 0.25f
                    }
                }
                for (cy in 0 until ch) {
                    val ru = max(0, cy - 1) * cw; val rc = cy * cw; val rd = min(ch - 1, cy + 1) * cw
                    for (cx in 0 until cw) {
                        cCb[rc + cx] = (tCb[ru + cx] + 2f * tCb[rc + cx] + tCb[rd + cx]) * 0.25f
                        cCr[rc + cx] = (tCr[ru + cx] + 2f * tCr[rc + cx] + tCr[rd + cx]) * 0.25f
                    }
                }
                IntStream.range(0, cores).parallel().forEach { tid ->
                    val yStart = (h * tid) / cores
                    val yEnd = (h * (tid + 1)) / cores
                    for (y in yStart until yEnd) {
                        val ro = y * w
                        val cy = min(ch - 1, y shr 2)
                        val cro = cy * cw
                        val vy2 = if (vy != null) vy[y] else 0f
                        for (x in 0 until w) {
                            val i = ro + x
                            val p = px[i]
                            val r0 = (p shr 16) and 255
                            val g0 = (p shr 8) and 255
                            val b0 = p and 255
                            val yv = (299 * r0 + 587 * g0 + 114 * b0) * 0.001f
                            val ci = cro + min(cw - 1, x shr 2)
                            val dk = 1f - ss(25f, 130f, yv)
                            val cwW = chStr * (0.40f + 0.60f * dk)
                            val cb = (b0 - yv) + (cCb[ci] - (b0 - yv)) * cwW
                            val cr = (r0 - yv) + (cCr[ci] - (r0 - yv)) * cwW
                            val rf = (yv + cr).coerceIn(0f, 255f)
                            val bf = (yv + cb).coerceIn(0f, 255f)
                            val gf = ((yv * 1000f - 299f * rf - 114f * bf) * (1f / 587f)).coerceIn(0f, 255f)
                            px[i] = evalPixel(rf, gf, bf, lut3d, lutStrideR, lutStrideG, vx, x, vy2, vigStr, amt, doBlend)
                        }
                    }
                }
                out.setPixels(px, 0, w, 0, 0, w, h)
                return out
            }

            // Xử lý theo dải <= 4M pixel (~16 MB) -> an toàn tuyệt đối cho 50 MP / 100 MP, chạy 8 lõi không khóa
            val stripH = (4_000_000 / w).coerceIn(128, h)
            val stripBuf = IntArray(w * stripH)
            var y0 = 0
            while (y0 < h) {
                val sh = min(stripH, h - y0)
                src.getPixels(stripBuf, 0, w, 0, y0, w, sh)
                val baseY = y0
                IntStream.range(0, cores).parallel().forEach { tid ->
                    val ly0 = (sh * tid) / cores
                    val ly1 = (sh * (tid + 1)) / cores
                    val iR = IDX_R; val iG = IDX_G; val iB = IDX_B; val fTab = FRAC
                    for (ly in ly0 until ly1) {
                        val ro = ly * w
                        val vy2 = if (vy != null) vy[baseY + ly] else 0f
                        for (x in 0 until w) {
                            val i = ro + x
                            val p = stripBuf[i]
                            val ri = (p shr 16) and 255
                            val gi = (p shr 8) and 255
                            val bi = p and 255
                            val base0 = iR[ri] + iG[gi] + iB[bi]
                            val dr = fTab[ri]; val dg = fTab[gi]; val db = fTab[bi]
                            val i001 = base0 + 3
                            val i010 = base0 + LUT_STRIDE_G; val i011 = i010 + 3
                            val i100 = base0 + LUT_STRIDE_R; val i101 = i100 + 3
                            val i110 = i100 + LUT_STRIDE_G; val i111 = i110 + 3

                            val c00r = lut3d[base0] + (lut3d[i001] - lut3d[base0]) * db
                            val c01r = lut3d[i010] + (lut3d[i011] - lut3d[i010]) * db
                            val c10r = lut3d[i100] + (lut3d[i101] - lut3d[i100]) * db
                            val c11r = lut3d[i110] + (lut3d[i111] - lut3d[i110]) * db
                            val r0y = c00r + (c01r - c00r) * dg
                            var rr = r0y + ((c10r + (c11r - c10r) * dg) - r0y) * dr

                            val c00g = lut3d[base0 + 1] + (lut3d[i001 + 1] - lut3d[base0 + 1]) * db
                            val c01g = lut3d[i010 + 1] + (lut3d[i011 + 1] - lut3d[i010 + 1]) * db
                            val c10g = lut3d[i100 + 1] + (lut3d[i101 + 1] - lut3d[i100 + 1]) * db
                            val c11g = lut3d[i110 + 1] + (lut3d[i111 + 1] - lut3d[i110 + 1]) * db
                            val g0y = c00g + (c01g - c00g) * dg
                            var gg = g0y + ((c10g + (c11g - c10g) * dg) - g0y) * dr

                            val c00b = lut3d[base0 + 2] + (lut3d[i001 + 2] - lut3d[base0 + 2]) * db
                            val c01b = lut3d[i010 + 2] + (lut3d[i011 + 2] - lut3d[i010 + 2]) * db
                            val c10b = lut3d[i100 + 2] + (lut3d[i101 + 2] - lut3d[i100 + 2]) * db
                            val c11b = lut3d[i110 + 2] + (lut3d[i111 + 2] - lut3d[i110 + 2]) * db
                            val b0y = c00b + (c01b - c00b) * dg
                            var bb = b0y + ((c10b + (c11b - c10b) * dg) - b0y) * dr

                            if (vx != null) {
                                val vig = vignetteGain(vx[x] + vy2, vigStr)
                                rr *= vig; gg *= vig; bb *= vig
                            }
                            if (doBlend) {
                                rr = ri + (rr - ri) * amt
                                gg = gi + (gg - gi) * amt
                                bb = bi + (bb - bi) * amt
                            }
                            val nr = (rr + 0.5f).toInt().coerceIn(0, 255)
                            val ng = (gg + 0.5f).toInt().coerceIn(0, 255)
                            val nb = (bb + 0.5f).toInt().coerceIn(0, 255)
                            stripBuf[i] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
                        }
                    }
                }
                out.setPixels(stripBuf, 0, w, 0, y0, w, sh)
                y0 += sh
            }
            out
        } catch (_: Throwable) {
            null
        }
    }

    private fun evalPixel(
        rf: Float, gf: Float, bf: Float,
        lut3d: FloatArray, lutStrideR: Int, lutStrideG: Int,
        vx: FloatArray?, x: Int, vy2: Float, vigStr: Float,
        amt: Float, doBlend: Boolean
    ): Int {
        val fr = rf * (16f / 255f); val fg = gf * (16f / 255f); val fb = bf * (16f / 255f)
        val r0 = fr.toInt().coerceIn(0, 15); val g0 = fg.toInt().coerceIn(0, 15); val b0 = fb.toInt().coerceIn(0, 15)
        val dr = fr - r0; val dg = fg - g0; val db = fb - b0
        val base0 = r0 * lutStrideR + g0 * lutStrideG + b0 * 3
        val i000 = base0; val i001 = base0 + 3
        val i010 = base0 + lutStrideG; val i011 = i010 + 3
        val i100 = base0 + lutStrideR; val i101 = i100 + 3
        val i110 = i100 + lutStrideG; val i111 = i110 + 3

        val c00r = lut3d[i000] + (lut3d[i001] - lut3d[i000]) * db
        val c01r = lut3d[i010] + (lut3d[i011] - lut3d[i010]) * db
        val c10r = lut3d[i100] + (lut3d[i101] - lut3d[i100]) * db
        val c11r = lut3d[i110] + (lut3d[i111] - lut3d[i110]) * db
        var rr = (c00r + (c01r - c00r) * dg) + ((c10r + (c11r - c10r) * dg) - (c00r + (c01r - c00r) * dg)) * dr

        val c00g = lut3d[i000 + 1] + (lut3d[i001 + 1] - lut3d[i000 + 1]) * db
        val c01g = lut3d[i010 + 1] + (lut3d[i011 + 1] - lut3d[i010 + 1]) * db
        val c10g = lut3d[i100 + 1] + (lut3d[i101 + 1] - lut3d[i100 + 1]) * db
        val c11g = lut3d[i110 + 1] + (lut3d[i111 + 1] - lut3d[i110 + 1]) * db
        var gg = (c00g + (c01g - c00g) * dg) + ((c10g + (c11g - c10g) * dg) - (c00g + (c01g - c00g) * dg)) * dr

        val c00b = lut3d[i000 + 2] + (lut3d[i001 + 2] - lut3d[i000 + 2]) * db
        val c01b = lut3d[i010 + 2] + (lut3d[i011 + 2] - lut3d[i010 + 2]) * db
        val c10b = lut3d[i100 + 2] + (lut3d[i101 + 2] - lut3d[i100 + 2]) * db
        val c11b = lut3d[i110 + 2] + (lut3d[i111 + 2] - lut3d[i110 + 2]) * db
        var bb = (c00b + (c01b - c00b) * dg) + ((c10b + (c11b - c10b) * dg) - (c00b + (c01b - c00b) * dg)) * dr

        if (vx != null) {
            val vig = vignetteGain(vx[x] + vy2, vigStr)
            rr *= vig; gg *= vig; bb *= vig
        }
        if (doBlend) {
            rr = rf + (rr - rf) * amt
            gg = gf + (gg - gf) * amt
            bb = bf + (bb - bf) * amt
        }
        val nr = (rr + 0.5f).toInt().coerceIn(0, 255)
        val ng = (gg + 0.5f).toInt().coerceIn(0, 255)
        val nb = (bb + 0.5f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
    }
}
