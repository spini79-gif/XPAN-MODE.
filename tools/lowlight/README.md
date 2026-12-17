# Thử nghiệm thuật toán LowLight (không cần build app)

- `proto.py`: bản numpy của thuật toán mới (`new_pipeline`) và mô phỏng thuật toán cũ (`old_pipeline`), dùng để tinh chỉnh tham số
  (`PARAMS`, `ROLL`, `TOL`, `WIN`) và đo: nhiễu còn lại ở vùng phẳng, độ sắc cạnh, quầng, PSNR/SSIM.
- `LowLightLut.java`: bản Java tương đương từng dòng với `LowLight.kt` (đã đối chiếu với numpy: ~63 dB, lệch tối đa 1-2 mức xám).
  Chạy: `java LowLightLut.java in.raw W H ISO out.raw [sharp detail] [tileX tileY]` (in.raw là RGB 8 bit liên tiếp).
- `OldPipe.java`: port tính toán của pipeline cũ, chỉ để so tốc độ.

Khi đổi hằng số trong `LowLight.kt` (F1, F2, BOOST1, BOOST2, R_LO, R_HI, TOL), đổi cùng giá trị ở các file trên để kết quả đo còn khớp.
